import asyncio
import csv
import importlib.util
import io
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from unittest.mock import patch


spec = importlib.util.spec_from_file_location("samples_csv", Path(__file__).with_name("10-samples-csv.py"))
samples_csv = importlib.util.module_from_spec(spec)
spec.loader.exec_module(samples_csv)


def telemetry_frames(*, invalid=False, unavailable=False, average_watts=0):
    body = bytearray(50)
    body[:8] = bytes.fromhex("0104022e142e0202")
    body[10:14] = bytes([0x2c, 1, 0xd2, 4])
    body[21:23] = bytes([42, 0])
    body[40:42] = average_watts.to_bytes(2, "little")
    if unavailable:
        body[10:18] = b"\xff" * 8
    body[-1] = (sum(body[4:-1]) + invalid) & 0xff
    return [
        bytes([0xfe, 2, 50, 4]).ljust(20, b"\x00"),
        bytes([0, 18]) + body[:18],
        bytes([1, 18]) + body[18:36],
        (bytes([0xff, 14]) + body[36:]).ljust(20, b"\x00"),
    ]


class SampleTests(unittest.TestCase):
    def test_partial_samples_have_requested_fields_without_stale_values(self):
        samples = samples_csv.Samples()
        motion = bytearray(20)
        motion[:2] = b"\xff\x11"
        motion[10:13] = bytes([5, 1, 30])
        with patch.object(samples_csv, "timestamp", return_value="sample-time"):
            for frame in telemetry_frames():
                samples.feed(frame)
            samples.feed(motion)
        output = io.StringIO()
        samples.write_csv(output)
        self.assertEqual(list(csv.reader(io.StringIO(output.getvalue()))), [
            ["timestamp", "power_w", "distance_m", "elapsed_s", "strokes_count", "cadence_spm"],
            ["sample-time", "300", "1234", "42", "", ""],
            ["sample-time", "", "", "", "261", "30"],
        ])

    def test_rejects_bad_frames_and_keeps_unavailable_values_empty(self):
        samples = samples_csv.Samples()
        errors = io.StringIO()
        with patch.object(samples_csv, "timestamp", return_value="sample-time"), redirect_stderr(errors):
            samples.feed(b"\x00")
            for frame in telemetry_frames(invalid=True):
                samples.feed(frame)
            for frame in telemetry_frames(unavailable=True):
                samples.feed(frame)
        self.assertEqual(samples.rows, [("sample-time", None, None, None, None, None)])
        self.assertIn("1 bytes", errors.getvalue())
        self.assertIn("invalid checksum", errors.getvalue())

    def test_requires_finite_positive_duration(self):
        for value in ("0", "-1", "inf", "nan"):
            with self.subTest(value=value), self.assertRaises(samples_csv.argparse.ArgumentTypeError):
                samples_csv.positive_seconds(value)
        self.assertEqual(samples_csv.positive_seconds("0.5"), 0.5)

    def test_existing_telemetry_script_uses_shared_decoder(self):
        spec = importlib.util.spec_from_file_location("old_telemetry", Path(__file__).with_name("03-telemetry.py"))
        old_telemetry = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(old_telemetry)
        output = io.StringIO()
        with redirect_stdout(output):
            receiver = old_telemetry.Telemetry(False)
            for frame in telemetry_frames(average_watts=362):
                receiver.feed(frame)
        self.assertIn("watts=300", output.getvalue())
        self.assertIn("distance_m=1234", output.getvalue())
        self.assertIn("avg_watts=362", output.getvalue())

    def test_decodes_average_power_as_little_endian_16_bit(self):
        body = bytearray(50)
        body[:8] = bytes.fromhex("0104022e142e0202")
        for watts in (0, 255, 256, 362, 513):
            with self.subTest(watts=watts):
                body[40:42] = watts.to_bytes(2, "little")
                self.assertEqual(samples_csv.decode_message(body)["avg_watts"], watts)


class PollTests(unittest.IsolatedAsyncioTestCase):
    async def test_polls_android_cycle_without_extra_wait(self):
        class FakeRower:
            now = 0.0
            labels = []

            async def send(self, label, frames, wait):
                self.labels.append((self.now, label, wait))
                self.now += 0.25

        rower = FakeRower()
        await samples_csv.poll(rower, 1.75, asyncio.Event(), lambda: rower.now)
        self.assertEqual(rower.labels, [
            (index * 0.25, "poll 19" if index % 3 == 2 else "poll 17", False)
            for index in range(7)
        ])

    async def test_disconnect_is_an_error(self):
        disconnected = asyncio.Event()
        disconnected.set()
        with self.assertRaisesRegex(ConnectionError, "disconnected"):
            await samples_csv.poll(None, 1, disconnected, lambda: 0)

    async def test_run_initializes_without_control_commands_and_respects_capture_deadline(self):
        sent = []

        class FakeClient:
            def __init__(self, address, disconnected_callback):
                self.disconnected_callback = disconnected_callback

            async def __aenter__(self):
                return self

            async def __aexit__(self, *args):
                pass

            async def start_notify(self, characteristic, callback):
                self.callback = callback

        class FakeRower:
            def __init__(self, client, log_notifications, log_writes):
                self.on_notification_callback = None

            def on_notification(self, sender, frame):
                if self.on_notification_callback:
                    self.on_notification_callback(frame)

            async def send(self, label, frames, wait=True):
                sent.append((label, frames))
                if not wait:
                    for frame in telemetry_frames():
                        self.on_notification(None, frame)
                    await asyncio.sleep(0.02)
                    for frame in telemetry_frames():
                        self.on_notification(None, frame)

        samples = samples_csv.Samples()
        stdout, stderr = io.StringIO(), io.StringIO()
        with patch.object(samples_csv, "BleakClient", FakeClient), patch.object(samples_csv, "Rower", FakeRower), \
                redirect_stdout(stdout), redirect_stderr(stderr):
            await samples_csv.run(0.01, samples, "fake")
        self.assertEqual(stdout.getvalue(), "")
        self.assertEqual(sent[:-1], list(samples_csv.SETUP))
        self.assertEqual(sent[-1], samples_csv.POLL[0])
        self.assertEqual(len(samples.rows), 1)
        self.assertIn("Collecting samples", stderr.getvalue())


if __name__ == "__main__":
    unittest.main()
