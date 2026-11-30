#!/usr/bin/env bash
set -euo pipefail

ADB="${ADB:-adb}"
PACKAGE="io.radrower"
DB_NAME="workouts.db"
serial=""
assume_yes=false

usage() {
    cat <<'EOF'
Usage: android/tools/backup-db.sh OUTPUT.db [--serial DEVICE] [--yes]

Creates a consistent SQLite backup of the connected Radrower app database.
The app must be installed as a debuggable build. The app is force-stopped
before copying, so do not run this during an active workout.
Existing output files are never overwritten.
EOF
}

if (($# == 0)); then
    usage >&2
    exit 2
fi

if [[ "$1" == "--help" || "$1" == "-h" ]]; then
    usage
    exit 0
fi

output="$1"
shift

while (($#)); do
    case "$1" in
        --serial|-s)
            if (($# < 2)); then
                echo "Missing device serial after $1." >&2
                exit 2
            fi
            serial="$2"
            shift 2
            ;;
        --yes|-y)
            assume_yes=true
            shift
            ;;
        --help|-h)
            usage
            exit 0
            ;;
        *)
            echo "Unknown argument: $1" >&2
            usage >&2
            exit 2
            ;;
    esac
done

if ! command -v "$ADB" >/dev/null 2>&1; then
    echo "adb was not found; install Android platform-tools or set ADB." >&2
    exit 1
fi

if ! command -v python3 >/dev/null 2>&1; then
    echo "python3 is required to create and validate the SQLite backup." >&2
    exit 1
fi

output_dir="$(dirname -- "$output")"
mkdir -p -- "$output_dir"
if [[ -e "$output" || -L "$output" ]]; then
    echo "Output already exists; refusing to overwrite: $output" >&2
    exit 1
fi
if [[ ! -w "$output_dir" ]]; then
    echo "Output directory is not writable: $output_dir" >&2
    exit 1
fi

mapfile -t connected_devices < <(
    "$ADB" devices | awk 'NR > 1 && $2 == "device" { print $1 }'
)

if [[ -z "$serial" ]]; then
    if ((${#connected_devices[@]} == 0)); then
        echo "No authorized Android device is connected." >&2
        exit 1
    elif ((${#connected_devices[@]} > 1)); then
        printf 'More than one device is connected; select one with --serial:\n' >&2
        printf '  %s\n' "${connected_devices[@]}" >&2
        exit 1
    fi
    serial="${connected_devices[0]}"
fi

if ! "$ADB" -s "$serial" get-state >/dev/null 2>&1; then
    echo "Device '$serial' is not connected and authorized." >&2
    exit 1
fi

if ! "$ADB" -s "$serial" shell run-as "$PACKAGE" id >/dev/null 2>&1; then
    echo "Cannot access $PACKAGE with run-as; install a debuggable Radrower build." >&2
    exit 1
fi

if [[ "$assume_yes" == false ]]; then
    if [[ ! -t 0 ]]; then
        echo "Run from a terminal or pass --yes after confirming no workout is active." >&2
        exit 1
    fi
    echo "This will force-stop Radrower. Do not continue during an active workout."
    read -r -p "Continue? [y/N] " answer
    if [[ ! "$answer" =~ ^[Yy]$ ]]; then
        echo "Backup cancelled."
        exit 1
    fi
fi

temp_dir="$(mktemp -d)"
output_tmp="$(mktemp "${output}.tmp.XXXXXX")"
cleanup() {
    rm -rf -- "$temp_dir"
    rm -f -- "$output_tmp"
}
trap cleanup EXIT

"$ADB" -s "$serial" shell am force-stop "$PACKAGE"

for name in "$DB_NAME" "$DB_NAME-wal" "$DB_NAME-shm"; do
    if ! "$ADB" -s "$serial" exec-out run-as "$PACKAGE" cat "databases/$name" \
        >"$temp_dir/$name" 2>/dev/null; then
        if [[ "$name" == "$DB_NAME" ]]; then
            echo "Could not read $DB_NAME from $PACKAGE." >&2
            exit 1
        fi
        rm -f -- "$temp_dir/$name"
    fi
done

if [[ ! -s "$temp_dir/$DB_NAME" ]]; then
    echo "The database file is missing or empty on the device." >&2
    exit 1
fi

python3 - "$temp_dir/$DB_NAME" "$output_tmp" <<'PY'
import sqlite3
import sys
from pathlib import Path

source_path = Path(sys.argv[1]).resolve()
output_path = Path(sys.argv[2])
source_uri = source_path.as_uri() + "?mode=ro"

source = sqlite3.connect(source_uri, uri=True)
try:
    if source.execute("PRAGMA integrity_check").fetchone() != ("ok",):
        raise SystemExit("Source database integrity check failed.")

    tables = {
        row[0]
        for row in source.execute(
            "SELECT name FROM sqlite_master WHERE type = 'table'"
        )
    }
    required_tables = {"workouts", "samples", "segments"}
    if not required_tables.issubset(tables):
        missing = ", ".join(sorted(required_tables - tables))
        raise SystemExit(f"Source database is missing expected table(s): {missing}")

    workout_count = source.execute("SELECT COUNT(*) FROM workouts").fetchone()[0]
    with sqlite3.connect(output_path) as backup:
        source.backup(backup)

    with sqlite3.connect(output_path) as backup:
        if backup.execute("PRAGMA integrity_check").fetchone() != ("ok",):
            raise SystemExit("Backup database integrity check failed.")
        if backup.execute("PRAGMA foreign_key_check").fetchall():
            raise SystemExit("Backup database has foreign-key violations.")
finally:
    source.close()

print(f"Validated backup: {workout_count} workout(s).")
PY

if ! ln -- "$output_tmp" "$output"; then
    echo "Could not create output file; it may already exist: $output" >&2
    exit 1
fi
rm -f -- "$output_tmp"

echo "Database backup saved to: $output"
