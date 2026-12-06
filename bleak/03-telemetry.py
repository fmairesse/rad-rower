"""Read rower metrics while keeping the connection alive, decoding like QZ.

Notification frames are reassembled into messages (header `fe 02 <length>
<frames>`, data frames `NN 12 ...`, last frame `ff <n> ...`) and decoded with
the offsets used by QZ (qdomyos-zwift, proformrower.cpp). Validated on our
rower: watts, distance, resistance (50-byte message), and cadence, stroke count,
pace and speed (`ff 11` frame). Also decoded from console readings on 2026-11-14
(docs/protocole-ble.md): elapsed time, calories, calories per hour (computed
from watts), average watts, paused time, average pace. Raw bytes are printed
next to the values.

Usage: poetry run python 03-telemetry.py [--raw] [--all] [--duration 60]
"""

import argparse
import asyncio

from bleak.exc import BleakError

from rower import MessageAssembler, add_connection_arguments, keep_alive, timestamp
from telemetry import decode_ff11_frame, decode_message


class Telemetry:
    def __init__(self, show_all):
        self.show_all = show_all
        self.assembler = MessageAssembler()

    def feed(self, frame):
        extra = decode_ff11_frame(frame)
        if extra is not None:
            print(f"[{timestamp()}] ff11 {format_values(extra)} | {frame.hex(' ')}", flush=True)

        message = self.assembler.feed(frame)
        if message is None:
            return
        values = decode_message(message.body)
        if values is None and not self.show_all:
            return
        checksum = "ok" if message.checksum_ok else "BAD"
        decoded = format_values(values) if values else "(unknown)"
        print(
            f"[{timestamp()}] {len(message.body)}B checksum={checksum} {decoded} | {message.body.hex(' ')}",
            flush=True,
        )


def format_values(values):
    return " ".join(f"{name}={value}" for name, value in values.items())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    add_connection_arguments(parser)
    parser.add_argument("--raw", action="store_true", help="also log every raw frame and every write")
    parser.add_argument("--all", action="store_true", help="also print messages that are not telemetry")
    args = parser.parse_args()
    telemetry = Telemetry(args.all)
    try:
        raise SystemExit(
            asyncio.run(
                keep_alive(
                    args.address,
                    args.interval,
                    args.duration,
                    on_notification=telemetry.feed,
                    log_notifications=args.raw,
                    log_writes=args.raw,
                )
            )
        )
    except (KeyboardInterrupt, BleakError) as error:
        print(f"[{timestamp()}] Stopped: {error!r}")
