#!/usr/bin/env bash
set -euo pipefail

ADB="${ADB:-adb}"
PACKAGE="io.radrower"
DB_NAME="workouts.db"
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
serial=""
assume_yes=false

usage() {
    cat <<'EOF'
Usage: android/tools/restore-db.sh INPUT.db [--serial DEVICE] [--yes]

Restores a SQLite database to the connected, debuggable RadRower app.
The app is force-stopped; do not run this during an active workout.
Existing app data is replaced. A backup is retained next to INPUT.db.
The input and phone databases must have matching Room schema identities.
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

input="$1"
shift
while (($#)); do
    case "$1" in
        --serial|-s)
            if (($# < 2)) || [[ -z "$2" ]]; then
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

for command in "$ADB" python3; do
    if ! command -v "$command" >/dev/null 2>&1; then
        echo "Required command not found: $command" >&2
        exit 1
    fi
done
if [[ ! -f "$input" || ! -r "$input" ]]; then
    echo "Input database is not a readable file: $input" >&2
    exit 1
fi

temp_dir="$(mktemp -d)"
staged=""
backup=""
cleanup() {
    if [[ -n "$staged" ]]; then
        if ! "$ADB" -s "$serial" shell run-as "$PACKAGE" rm -f "$staged"; then
            echo "Could not remove staged file on the device: $staged" >&2
        fi
    fi
    rm -rf -- "$temp_dir"
}
trap cleanup EXIT

python3 - "$input" "$temp_dir/restore.db" <<'PY'
from contextlib import closing
import sqlite3
import sys
from pathlib import Path

with closing(sqlite3.connect(Path(sys.argv[1]).resolve().as_uri() + "?mode=ro", uri=True)) as source, \
        closing(sqlite3.connect(sys.argv[2])) as output:
    source.backup(output)
with closing(sqlite3.connect(Path(sys.argv[2]).resolve().as_uri() + "?mode=ro", uri=True)) as source:
    if source.execute("PRAGMA integrity_check").fetchall() != [("ok",)]:
        raise SystemExit("Input database integrity check failed.")
    if source.execute("PRAGMA foreign_key_check").fetchall():
        raise SystemExit("Input database has foreign-key violations.")
    tables = {row[0] for row in source.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    if not {"workouts", "samples", "segments", "room_master_table"}.issubset(tables):
        raise SystemExit("Input database is missing required RadRower tables.")
    identity = source.execute("SELECT identity_hash FROM room_master_table WHERE id=42").fetchone()
    if identity is None or not identity[0]:
        raise SystemExit("Input database is missing its Room identity.")
PY

mapfile -t connected_devices < <(
    "$ADB" devices | awk 'NR > 1 && $2 == "device" { print $1 }'
)
if [[ -z "$serial" ]]; then
    if ((${#connected_devices[@]} != 1)); then
        echo "Connect exactly one authorized device or select one with --serial." >&2
        exit 1
    fi
    serial="${connected_devices[0]}"
fi
if ! "$ADB" -s "$serial" get-state >/dev/null 2>&1; then
    echo "Device '$serial' is not connected and authorized." >&2
    exit 1
fi
if ! "$ADB" -s "$serial" shell run-as "$PACKAGE" id >/dev/null 2>&1; then
    echo "Cannot access $PACKAGE with run-as; install a debuggable RadRower build." >&2
    exit 1
fi

if [[ "$assume_yes" == false ]]; then
    if [[ ! -t 0 ]]; then
        echo "Run from a terminal or pass --yes after confirming no workout is active." >&2
        exit 1
    fi
    echo "This will force-stop RadRower and replace its database. Do not continue during a workout."
    read -r -p "Continue? [y/N] " answer
    if [[ ! "$answer" =~ ^[Yy]$ ]]; then
        echo "Restore cancelled."
        exit 1
    fi
fi

backup="$(mktemp "${input}.before-restore.XXXXXX")"
rm -- "$backup"
"$SCRIPT_DIR/backup-db.sh" "$backup" --serial "$serial" --yes
echo "Pre-restore backup retained at: $backup"

python3 - "$temp_dir/restore.db" "$backup" <<'PY'
from contextlib import closing
import sqlite3
import sys
from pathlib import Path

def identity(path):
    with closing(sqlite3.connect(Path(path).resolve().as_uri() + "?mode=ro", uri=True)) as db:
        version = db.execute("PRAGMA user_version").fetchone()[0]
        row = db.execute("SELECT identity_hash FROM room_master_table WHERE id=42").fetchone()
        if row is None or not row[0]:
            raise SystemExit(f"Missing Room identity: {path}")
        return version, row[0]

if identity(sys.argv[1]) != identity(sys.argv[2]):
    raise SystemExit("Input and phone database schemas differ; restore aborted.")
PY

staged="$("$ADB" -s "$serial" shell run-as "$PACKAGE" mktemp "databases/.restore.XXXXXX")"
staged="${staged%$'\r'}"
if [[ ! "$staged" =~ ^databases/\.restore\.[a-zA-Z0-9]+$ ]]; then
    echo "Unexpected staged file path returned by device: $staged" >&2
    staged=""
    exit 1
fi

if ! "$ADB" -s "$serial" shell -T "run-as $PACKAGE sh -c 'cat > $staged'" <"$temp_dir/restore.db" ||
   ! "$ADB" -s "$serial" exec-out run-as "$PACKAGE" cat "$staged" >"$temp_dir/staged.db" ||
   ! cmp -s -- "$temp_dir/restore.db" "$temp_dir/staged.db"; then
    echo "Database transfer failed verification; the phone database was not replaced." >&2
    exit 1
fi

if ! "$ADB" -s "$serial" shell run-as "$PACKAGE" rm -f \
    "databases/$DB_NAME-wal" "databases/$DB_NAME-shm" ||
   ! "$ADB" -s "$serial" shell run-as "$PACKAGE" mv "$staged" "databases/$DB_NAME"; then
    echo "Restore failed. Keep the app stopped; recovery backup: $backup" >&2
    exit 1
fi
staged=""
if ! "$ADB" -s "$serial" exec-out run-as "$PACKAGE" cat "databases/$DB_NAME" >"$temp_dir/installed.db" ||
   ! cmp -s -- "$temp_dir/restore.db" "$temp_dir/installed.db"; then
    echo "Installed database verification failed. Keep the app stopped; recovery backup: $backup" >&2
    exit 1
fi
echo "Database restored and verified. Reopen RadRower manually."
