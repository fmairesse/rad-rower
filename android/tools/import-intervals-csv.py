#!/usr/bin/env python3
"""Reconstruct RadRower summaries from an Intervals.icu CSV export."""

import argparse
from contextlib import closing
import csv
import hashlib
import json
import math
import os
from pathlib import Path
import shlex
import sqlite3
import subprocess
import sys
import tempfile
import uuid
from datetime import datetime, timedelta, timezone
from zoneinfo import ZoneInfo

TOOLS = Path(__file__).resolve().parent
SCHEMA = TOOLS.parent / "app/schemas/io.radrower.core.data.RadRowerDatabase/1.json"
PACKAGE = "io.radrower"
HEADERS = (
    "id", "Date", "Distance", "Moving Time", "Avg HR", "Avg Power",
    "Avg Speed", "Calories", "Pace",
)
SqlValue = str | int | float | None


def parse_date(value: str) -> datetime:
    local = datetime.fromisoformat(value)
    if local.tzinfo is not None:
        raise ValueError("expected a local date without a UTC offset")
    paris = ZoneInfo("Europe/Paris")
    first = local.replace(tzinfo=paris, fold=0)
    second = local.replace(tzinfo=paris, fold=1)
    if first.utcoffset() != second.utcoffset():
        raise ValueError("ambiguous or nonexistent Europe/Paris local time")
    return first


def read_workouts(path: Path) -> list[dict[str, SqlValue]]:
    workouts = []
    seen = set()
    with path.open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.reader(stream, strict=True)
        headers = next(reader, [])
        if len(headers) != len(set(headers)):
            raise ValueError("CSV header contains duplicate columns")
        missing = set(HEADERS) - set(headers)
        if missing:
            raise ValueError(f"CSV header is missing columns: {', '.join(sorted(missing))}")
        for cells in reader:
            line = reader.line_num
            if len(cells) != len(headers):
                raise ValueError(f"Line {line}: expected {len(headers)} columns, got {len(cells)}")
            row = dict(zip(headers, cells))

            def number(column: str, *, optional: bool = False, positive: bool = False) -> float | None:
                text = row[column].strip()
                if optional and not text:
                    return None
                try:
                    value = float(text)
                except ValueError as error:
                    raise ValueError(f"Line {line}, {column}: expected a number") from error
                if not math.isfinite(value) or value < 0 or (positive and value == 0):
                    raise ValueError(f"Line {line}, {column}: invalid nonnegative/positive number")
                return value

            source_id = row["id"].strip()
            if not source_id or source_id in seen:
                raise ValueError(f"Line {line}, id: empty or duplicate activity ID")
            seen.add(source_id)
            try:
                start = parse_date(row["Date"].strip())
            except ValueError as error:
                raise ValueError(f"Line {line}, Date: {error}") from error
            distance = number("Distance", positive=True)
            duration = number("Moving Time", positive=True)
            assert distance is not None and duration is not None
            if not (duration * 1000).is_integer() or duration * 1000 > 2**63 - 1:
                raise ValueError(f"Line {line}, Moving Time: expected a duration representable in milliseconds")
            try:
                end = (start.astimezone(timezone.utc) + timedelta(seconds=duration)).astimezone(start.tzinfo)
            except OverflowError as error:
                raise ValueError(f"Line {line}, Moving Time: end date is out of range") from error
            heart_rate = number("Avg HR", optional=True)
            if heart_rate is not None and (
                heart_rate == 0 or not heart_rate.is_integer() or heart_rate > 2**31 - 1
            ):
                raise ValueError(f"Line {line}, Avg HR: expected a positive integer or an empty cell")
            power = number("Avg Power", optional=True)
            calories = number("Calories")
            number("Avg Speed")
            number("Pace")
            speed = distance / duration * 3.6
            pace = 500 * duration / distance
            if not math.isfinite(speed) or not math.isfinite(pace):
                raise ValueError(f"Line {line}, Distance/Moving Time: derived values are out of range")
            start_offset = start.utcoffset()
            end_offset = end.utcoffset()
            assert start_offset is not None and end_offset is not None
            workouts.append({
                "id": str(uuid.uuid5(uuid.NAMESPACE_URL, f"https://intervals.icu/activities/{source_id}")),
                "startedAtEpochMs": round(start.timestamp() * 1000),
                "startedOffsetS": int(start_offset.total_seconds()),
                "endedAtEpochMs": round(end.timestamp() * 1000),
                "endedOffsetS": int(end_offset.total_seconds()),
                "lastSampleAtEpochMs": round(end.timestamp() * 1000),
                "lastSampleOffsetS": int(end_offset.total_seconds()),
                "status": "completed",
                "partial": 0,
                "sampleCount": 0,
                "activeMs": round(duration * 1000),
                "distanceM": distance,
                "caloriesKcal": calories,
                "elapsedS": duration,
                "cadenceTotalSpm": 0.0,
                "cadenceSampleCount": 0,
                "averagePowerW": power,
                "averageHeartRateBpm": int(heart_rate) if heart_rate is not None else None,
                "averageSpeedKmh": speed,
                "averagePaceSPer500M": pace,
                "exported": 1,
            })
    if not workouts:
        raise ValueError("CSV contains no workouts")
    return workouts


def inspect_database(path: Path) -> tuple[int, str, int]:
    with closing(sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True)) as db:
        if db.execute("PRAGMA integrity_check").fetchall() != [("ok",)]:
            raise ValueError(f"Database integrity check failed: {path}")
        if db.execute("PRAGMA foreign_key_check").fetchall():
            raise ValueError(f"Database foreign-key check failed: {path}")
        version = db.execute("PRAGMA user_version").fetchone()[0]
        identity = db.execute("SELECT identity_hash FROM room_master_table WHERE id=42").fetchone()
        if identity is None:
            raise ValueError(f"Missing Room identity: {path}")
        return version, identity[0], db.execute("SELECT COUNT(*) FROM workouts").fetchone()[0]


def generate_database(workouts: list[dict[str, SqlValue]], output: Path) -> None:
    schema = json.loads(SCHEMA.read_text())["database"]
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".radrower-import-", dir=output.parent) as directory:
        temporary = Path(directory) / "workouts.db"
        with closing(sqlite3.connect(temporary)) as db, db:
            db.execute("PRAGMA foreign_keys=ON")
            for entity in schema["entities"]:
                table = entity["tableName"]
                db.execute(entity["createSql"].replace("${TABLE_NAME}", table))
                for index in entity.get("indices", []):
                    db.execute(index["createSql"].replace("${TABLE_NAME}", table))
            for query in schema["setupQueries"]:
                db.execute(query)
            db.execute(f"PRAGMA user_version={int(schema['version'])}")
            columns = ", ".join(workouts[0])
            placeholders = ", ".join(f":{column}" for column in workouts[0])
            db.executemany(f"INSERT INTO workouts ({columns}) VALUES ({placeholders})", workouts)
        expected = (schema["version"], schema["identityHash"], len(workouts))
        if inspect_database(temporary) != expected:
            raise ValueError("Generated database metadata does not match the Room schema")
        temporary.chmod(0o600)
        os.link(temporary, output)


def adb(serial: str, *args: str, data: bytes | None = None) -> bytes:
    result = subprocess.run(
        [os.environ.get("ADB", "adb"), "-s", serial, *args],
        input=data, stdin=subprocess.DEVNULL if data is None else None,
        capture_output=True, timeout=120, check=True,
    )
    return result.stdout


def select_device(serial: str | None) -> str:
    if serial:
        adb(serial, "get-state")
        return serial
    result = subprocess.run(
        [os.environ.get("ADB", "adb"), "devices"],
        stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=30, check=True,
    )
    devices = [
        parts[0] for line in result.stdout.splitlines()
        if len(parts := line.split()) == 2 and parts[1] == "device"
    ]
    if len(devices) != 1:
        raise ValueError("Expected exactly one authorized device; connect one or select it with --serial")
    return devices[0]


def deploy_database(output: Path, serial: str | None) -> Path:
    serial = select_device(serial)
    adb(serial, "shell", "run-as", PACKAGE, "id")
    print("Deployment force-stops RadRower. Do not continue during a workout.")
    if input("Confirm no workout is active and deploy? [y/N] ").strip().lower() != "y":
        raise ValueError("Deployment cancelled; generated database is unchanged")
    backup = output.with_name(f"{output.name}.before-deploy-{uuid.uuid4().hex}.db")
    backup_command = [
        str(TOOLS / "backup-db.sh"), str(backup),
        "--serial", serial, "--yes",
    ]
    subprocess.run(backup_command, stdin=subprocess.DEVNULL, check=True, timeout=180)
    print(f"Pre-deployment backup retained at: {backup}", flush=True)
    old_version, old_identity, count = inspect_database(backup)
    if count:
        raise ValueError(f"Refusing to replace {count} existing workout(s). Backup: {backup}")
    new_version, new_identity, _ = inspect_database(output)
    if (old_version, old_identity) != (new_version, new_identity):
        raise ValueError(f"Incompatible phone schema; update the app without clearing data first. Backup: {backup}")

    staged = f"databases/import-{uuid.uuid4().hex}.db"
    payload = output.read_bytes()
    expected_hash = hashlib.sha256(payload).digest()
    try:
        command = f"run-as {PACKAGE} sh -c {shlex.quote(f'cat > {staged}')}"
        # The shell protocol waits for the remote write to finish, unlike exec-in.
        adb(serial, "shell", "-T", command, data=payload)
        staged_bytes = adb(serial, "exec-out", "run-as", PACKAGE, "cat", staged)
        if hashlib.sha256(staged_bytes).digest() != expected_hash:
            raise ValueError("Staged database differs from the generated file")
        adb(serial, "shell", "run-as", PACKAGE, "rm", "-f",
            "databases/workouts.db-wal", "databases/workouts.db-shm")
        adb(serial, "shell", "run-as", PACKAGE, "mv", staged, "databases/workouts.db")
        installed = adb(serial, "exec-out", "run-as", PACKAGE, "cat", "databases/workouts.db")
        if hashlib.sha256(installed).digest() != expected_hash:
            raise ValueError("Installed database differs from the generated file")
    except (OSError, ValueError, subprocess.SubprocessError):
        print(f"Deployment failed. App remains stopped. Recovery backup: {backup}", file=sys.stderr)
        try:
            adb(serial, "shell", "run-as", PACKAGE, "rm", "-f", staged)
        except (OSError, subprocess.SubprocessError) as cleanup_error:
            print(f"Could not remove staged file {staged}: {cleanup_error}", file=sys.stderr)
        raise
    else:
        adb(serial, "shell", "run-as", PACKAGE, "rm", "-f", staged)
    print("Deployment verified. Reopen RadRower manually when the rower is off.")
    return backup


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv", type=Path, help="Intervals.icu CSV with local Europe/Paris dates")
    parser.add_argument("output", type=Path, help="new SQLite output file (never overwritten)")
    parser.add_argument("--deploy", action="store_true", help="back up and replace an empty phone database")
    parser.add_argument("--serial", help="adb device serial, used with --deploy")
    args = parser.parse_args()
    if args.serial and not args.deploy:
        parser.error("--serial requires --deploy")
    try:
        if args.output.exists() or args.output.is_symlink():
            raise ValueError(f"Output already exists: {args.output}")
        workouts = read_workouts(args.csv)
        generate_database(workouts, args.output)
        with closing(sqlite3.connect(args.output)) as db:
            distance, duration = db.execute("SELECT SUM(distanceM), SUM(elapsedS) FROM workouts").fetchone()
        print(
            f"Created {args.output}: {len(workouts)} workout(s), "
            f"{distance:g} m, {duration:g} active seconds."
        )
        if args.deploy:
            deploy_database(args.output, args.serial)
    except subprocess.CalledProcessError as error:
        detail = error.stderr
        if isinstance(detail, bytes):
            detail = detail.decode(errors="replace")
        parser.exit(1, f"Command failed: {error.cmd}\n{detail or ''}\n")
    except (OSError, ValueError, csv.Error, sqlite3.Error, subprocess.TimeoutExpired, EOFError) as error:
        parser.exit(1, f"Import failed: {error}\n")


if __name__ == "__main__":
    main()
