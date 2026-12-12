"""Decoders for the telemetry messages observed on the ProForm Sport RL."""

from rower import FRAME_SIZE, u16


RESISTANCE_LEVELS = {
    0x01: 1, 0x03: 2, 0x04: 3, 0x06: 4, 0x07: 5, 0x08: 5, 0x09: 6, 0x0B: 7,
    0x0C: 8, 0x0D: 8, 0x0E: 9, 0x10: 10, 0x11: 11, 0x13: 12, 0x14: 13,
    0x15: 13, 0x16: 14, 0x18: 15, 0x19: 16, 0x1A: 16, 0x1B: 17, 0x1D: 18,
    0x1E: 19, 0x20: 20, 0x22: 21, 0x23: 22, 0x25: 23, 0x26: 24, 0x27: 24,
}

CALORIES_SCALE = 100_000
CALS_HOUR_SLOPE = 3.2438
CALS_HOUR_OFFSET = 174.66


def pace_fields(pace):
    """`pace` is seconds per 500 m; speed = 1800 / pace km/h (QZ formula)."""
    if not pace:
        return {"pace_500m": "-", "speed_kmh": 0.0}
    return {"pace_500m": f"{pace // 60}:{pace % 60:02d}", "speed_kmh": round(1800 / pace, 2)}


def u32(data, offset):
    return u16(data, offset) | u16(data, offset + 2) << 16


def decode_message(body):
    """Return decoded telemetry fields, or None for unknown messages."""
    if len(body) >= 4 and body[:3] == b"\x01\x04\x02" and body[3] in (0x2E, 0x30, 0x31) and len(body) == body[3] + 4:
        if body[10:18] == b"\xff" * 8:
            return {"state": "no data (0xff)"}
        resistance = "unset" if body[9] == 0 else RESISTANCE_LEVELS.get(body[9], f"?0x{body[9]:02x}")
        values = {
            "watts": u16(body, 10),
            "resistance": resistance,
            "distance_m": u16(body, 12),
        }
        if body[3] == 0x2E:
            values["time_s"] = u16(body, 21)
            values["calories"] = round(u32(body, 34) / CALORIES_SCALE, 2)
            values["avg_watts"] = u16(body, 40)
            values["paused_s"] = body[45]
            if values["watts"]:
                values["cals_per_hour"] = round(CALS_HOUR_SLOPE * values["watts"] + CALS_HOUR_OFFSET)
        return values
    if len(body) == 33 and body.startswith(bytes.fromhex("0104021d141d0202")):
        return pace_fields(u16(body, 27))
    return None


def decode_ff11_frame(frame):
    """Decode cadence, stroke count and pace from a standalone motion frame."""
    if len(frame) != FRAME_SIZE or frame[:2] != b"\xff\x11" or any(frame[2:10]):
        return None
    return {
        "cadence_spm": frame[12],
        "strokes": u16(frame, 10),
        **pace_fields(u16(frame, 13)),
        "avg_pace_500m": pace_fields(u16(frame, 15))["pace_500m"],
    }
