import asyncio
import importlib.util
import io
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch


spec = importlib.util.spec_from_file_location("poll_benchmark", Path(__file__).with_name("09-poll-benchmark.py"))
benchmark = importlib.util.module_from_spec(spec)
spec.loader.exec_module(benchmark)


def frame(data):
    return bytes(data).ljust(20, b"\x00")


class MeasurementTests(unittest.TestCase):
    def test_notifications_count_complete_invalid_and_interrupted_messages(self):
        stats = benchmark.Measurements()
        header = frame([0xfe, 2, 8, 2])
        body = [1, 4, 2, 4, 2, 4, 0x81, 0x87]
        stats.on_notification(header)
        stats.on_notification(frame([0xff, 8, *body]))
        stats.on_notification(header)
        stats.on_notification(frame([0xff, 8, *body[:-1], 0]))
        stats.on_notification(header)
        stats.on_notification(header)
        stats.on_notification(frame([0xff, 0x11] + [0] * 8 + [1]))

        self.assertEqual(stats.notifications, 7)
        self.assertEqual(stats.valid_messages[8], 1)
        self.assertEqual(stats.bad_checksums, 1)
        self.assertEqual(stats.incomplete_messages, 2)
        self.assertEqual(stats.motion_frames, 1)

    def test_positive_seconds_rejects_nonfinite_and_nonpositive_values(self):
        for value in ("0", "-1", "nan", "inf"):
            with self.subTest(value=value), self.assertRaises(benchmark.argparse.ArgumentTypeError):
                benchmark.positive_seconds(value)
        self.assertEqual(benchmark.positive_seconds("0.1"), 0.1)


class BenchmarkTests(unittest.IsolatedAsyncioTestCase):
    async def test_slow_poll_starts_next_immediately_without_catching_up(self):
        class FakeClock:
            now = 0.0

            def time(self):
                return self.now

            async def sleep(self, delay):
                self.now += max(0, delay)

        class FakeRower:
            async def send(self, label, frames, wait):
                clock.now += 0.26 if not stats.poll_durations else 0.01

        clock = FakeClock()
        stats = benchmark.Measurements()
        disconnected = asyncio.Event()
        fake_asyncio = SimpleNamespace(get_running_loop=lambda: clock, sleep=clock.sleep)
        with patch.object(benchmark, "asyncio", fake_asyncio), redirect_stdout(io.StringIO()):
            await benchmark.benchmark(FakeRower(), stats, 0.1, 0.48, disconnected)
        self.assertEqual(len(stats.poll_starts), 4)
        for actual, expected in zip(stats.poll_starts, (0.0, 0.26, 0.36, 0.46)):
            self.assertAlmostEqual(actual, expected)

    async def test_poll_alternates_and_reports_measurements(self):
        class FakeRower:
            async def send(self, label, frames, wait):
                self.assertions.append((label, frames, wait))

            def __init__(self):
                self.assertions = []

        rower = FakeRower()
        stats = benchmark.Measurements()
        output = io.StringIO()
        with redirect_stdout(output):
            await benchmark.benchmark(rower, stats, 0.005, 0.03, asyncio.Event())
        self.assertGreaterEqual(len(rower.assertions), 2)
        self.assertEqual([entry[0] for entry in rower.assertions[:2]], ["poll 17", "poll 19"])
        self.assertTrue(all(not entry[2] for entry in rower.assertions))
        self.assertEqual(sum(stats.poll_counts.values()), len(rower.assertions))
        self.assertIn("Actual intervals:", output.getvalue())

    async def test_disconnect_is_reported_as_error(self):
        class FakeRower:
            async def send(self, label, frames, wait):
                disconnected.set()

        disconnected = asyncio.Event()
        output = io.StringIO()
        with redirect_stdout(output), self.assertRaisesRegex(ConnectionError, "disconnected"):
            await benchmark.benchmark(FakeRower(), benchmark.Measurements(), 0.001, 0.01, disconnected)
        self.assertIn("Polls sent:", output.getvalue())


if __name__ == "__main__":
    unittest.main()
