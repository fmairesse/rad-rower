"""Capture partial sample updates as CSV using the Android polling cycle.

Usage: poetry run python 10-samples-csv.py 60 > samples.csv
"""

import argparse
import asyncio
import csv
import math
import sys
from contextlib import redirect_stdout

from bleak import BleakClient

from rower import FRAME_SIZE, MessageAssembler, NOTIFY_CHAR_UUID, POLL, Rower, SETUP, find_address, timestamp
from telemetry import decode_ff11_frame, decode_message


class Samples:
    def __init__(self):
        self.assembler = MessageAssembler()
        self.rows = []

    def feed(self, frame):
        if len(frame) != FRAME_SIZE:
            self.assembler.reset()
            print(f"Ignored notification of {len(frame)} bytes.", file=sys.stderr)
            return
        motion = decode_ff11_frame(frame)
        if motion is not None:
            self.rows.append((timestamp(), None, None, None, motion["strokes"], motion["cadence_spm"]))
        message = self.assembler.feed(frame)
        if message is None:
            return
        if not message.checksum_ok:
            print("Ignored message with invalid checksum.", file=sys.stderr)
            return
        values = decode_message(message.body)
        if values is not None:
            self.rows.append((
                timestamp(), values.get("watts"), values.get("distance_m"),
                values.get("time_s"), None, None,
            ))

    def write_csv(self, output):
        writer = csv.writer(output, lineterminator="\n")
        writer.writerow(("timestamp", "power_w", "distance_m", "elapsed_s", "strokes_count", "cadence_spm"))
        writer.writerows(self.rows)


async def poll(rower, deadline, disconnected, now):
    cycle = (POLL[0], POLL[0], POLL[1])
    index = 0
    while now() < deadline:
        if disconnected.is_set():
            raise ConnectionError("Rower disconnected during polling.")
        label, frames = cycle[index]
        await asyncio.wait_for(rower.send(label, frames, wait=False), timeout=15)
        index = (index + 1) % len(cycle)
    if disconnected.is_set():
        raise ConnectionError("Rower disconnected during polling.")


async def run(duration, samples, address=None):
    if address is None:
        with redirect_stdout(sys.stderr):
            address = await find_address()
        if address is None:
            raise ConnectionError("Rower not found.")
    disconnected = asyncio.Event()
    async with BleakClient(address, disconnected_callback=lambda _: disconnected.set()) as client:
        rower = Rower(client, log_notifications=False, log_writes=False)
        await client.start_notify(NOTIFY_CHAR_UUID, rower.on_notification)
        print("Initializing connection...", file=sys.stderr)
        for label, frames in SETUP:
            if disconnected.is_set():
                raise ConnectionError("Rower disconnected during initialization.")
            await asyncio.wait_for(rower.send(label, frames), timeout=5 * len(frames) + 2)
        if disconnected.is_set():
            raise ConnectionError("Rower disconnected during initialization.")
        print(f"Collecting samples for {duration:g} seconds...", file=sys.stderr)
        now = asyncio.get_running_loop().time
        deadline = now() + duration
        rower.on_notification_callback = lambda frame: samples.feed(frame) if now() < deadline else None
        await poll(rower, deadline, disconnected, now)
    if not samples.rows:
        raise RuntimeError("No decoded samples received.")


def positive_seconds(value):
    seconds = float(value)
    if not math.isfinite(seconds) or seconds <= 0:
        raise argparse.ArgumentTypeError("duration must be a finite positive number of seconds")
    return seconds


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("duration", type=positive_seconds, help="polling duration in seconds")
    parser.add_argument("--address", help="skip the scan and connect to this address")
    args = parser.parse_args()
    samples = Samples()
    try:
        asyncio.run(run(args.duration, samples, args.address))
    finally:
        samples.write_csv(sys.stdout)
