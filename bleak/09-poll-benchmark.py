"""Measure polling and notification throughput without logging individual frames.

Usage: poetry run python 09-poll-benchmark.py [--interval 0.1] [--duration 60]
"""

import argparse
import asyncio
import math
from collections import Counter

from bleak import BleakClient

from rower import MessageAssembler, NOTIFY_CHAR_UUID, POLL, Rower, SETUP, find_address


class Measurements:
    def __init__(self):
        self.assembler = MessageAssembler()
        self.notifications = 0
        self.motion_frames = 0
        self.valid_messages = Counter()
        self.bad_checksums = 0
        self.incomplete_messages = 0
        self.poll_starts = []
        self.poll_durations = []
        self.poll_counts = Counter()

    def on_notification(self, frame):
        self.notifications += 1
        if len(frame) == 20 and frame[:2] == b"\xff\x11" and not any(frame[2:10]):
            self.motion_frames += 1

        was_assembling = self.assembler.received != 0
        new_header = len(frame) == 20 and frame[:2] == b"\xfe\x02"
        result = self.assembler.feed(frame)
        if was_assembling and (new_header or (result is None and self.assembler.received == 0)):
            self.incomplete_messages += 1
        if result is not None:
            if result.checksum_ok:
                self.valid_messages[len(result.body)] += 1
            else:
                self.bad_checksums += 1

    def report(self, elapsed, interval):
        intervals = [b - a for a, b in zip(self.poll_starts, self.poll_starts[1:])]

        def summarize(values):
            if not values:
                return "n/a"
            ordered = sorted(values)
            p95 = ordered[math.ceil(0.95 * len(ordered)) - 1]
            return (
                f"min={ordered[0] * 1000:.1f} avg={sum(ordered) / len(ordered) * 1000:.1f} "
                f"p95={p95 * 1000:.1f} max={ordered[-1] * 1000:.1f} ms"
            )

        print(f"Polling elapsed: {elapsed:.2f} s; requested interval: {interval * 1000:.1f} ms")
        print(f"Polls sent: 17={self.poll_counts['poll 17']}, 19={self.poll_counts['poll 19']}")
        print(f"Actual intervals: {summarize(intervals)}")
        print(f"Poll write durations: {summarize(self.poll_durations)}")
        print(f"Intervals above 110% of target: {sum(value > interval * 1.1 for value in intervals)}")
        print(f"Notifications: {self.notifications}; motion frames: {self.motion_frames}")
        print(f"Valid complete messages by body length: {dict(sorted(self.valid_messages.items()))}")
        print(f"Invalid checksums: {self.bad_checksums}")
        print(f"Incomplete messages: {self.incomplete_messages + (self.assembler.received != 0)}")
        print("Notification totals include any drain period; response-to-poll mapping is not established.")


async def benchmark(rower, measurements, interval, duration, disconnected):
    loop = asyncio.get_running_loop()
    started = loop.time()
    index = 0
    elapsed = None
    try:
        while loop.time() - started < duration:
            if disconnected.is_set():
                raise ConnectionError("Rower disconnected during polling.")
            label, frames = POLL[index % len(POLL)]
            poll_started = loop.time()
            measurements.poll_starts.append(poll_started)
            await rower.send(label, frames, wait=False)
            measurements.poll_durations.append(loop.time() - poll_started)
            measurements.poll_counts[label] += 1
            index += 1
            next_at = min(poll_started + interval, started + duration)
            await asyncio.sleep(max(0, next_at - loop.time()))
        if disconnected.is_set():
            raise ConnectionError("Rower disconnected during polling.")
        elapsed = loop.time() - started
        await asyncio.sleep(1)
        if disconnected.is_set():
            raise ConnectionError("Rower disconnected during the final drain period.")
    finally:
        measurements.report(elapsed if elapsed is not None else loop.time() - started, interval)


async def run(interval, duration, address):
    if address is None:
        address = await find_address()
        if address is None:
            return 1
    disconnected = asyncio.Event()
    async with BleakClient(address, disconnected_callback=lambda _: disconnected.set()) as client:
        measurements = Measurements()
        rower = Rower(client, measurements.on_notification, log_notifications=False, log_writes=False)
        await client.start_notify(NOTIFY_CHAR_UUID, rower.on_notification)
        print("Initializing connection...")
        for label, frames in SETUP:
            await rower.send(label, frames)
        measurements = Measurements()
        rower.on_notification_callback = measurements.on_notification
        print("Measuring polling; individual frames are not logged.")
        await benchmark(rower, measurements, interval, duration, disconnected)
    return 0


def positive_seconds(value):
    seconds = float(value)
    if not math.isfinite(seconds) or seconds <= 0:
        raise argparse.ArgumentTypeError("must be a finite positive number of seconds")
    return seconds


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--interval", type=positive_seconds, default=0.1, help="seconds between polls")
    parser.add_argument("--duration", type=positive_seconds, default=60, help="polling duration in seconds")
    parser.add_argument("--address", help="skip the scan and connect to this address")
    args = parser.parse_args()
    try:
        raise SystemExit(asyncio.run(run(args.interval, args.duration, args.address)))
    except KeyboardInterrupt:
        raise SystemExit("Interrupted.")
