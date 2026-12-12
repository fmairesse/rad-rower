#!/usr/bin/env python3
import os
from contextlib import closing
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest


def fake_adb():
    root = Path(os.environ["FAKE_ADB_ROOT"])
    args = sys.argv[1:]
    if args == ["devices"]:
        print("List of devices attached\nphone\tdevice")
        return
    if args[:2] != ["-s", "phone"]:
        sys.exit(1)
    args = args[2:]
    if args == ["get-state"]:
        print("device")
    elif args == ["shell", "am", "force-stop", "io.radrower"]:
        (root / "stopped").touch()
    elif args[:4] == ["shell", "run-as", "io.radrower", "id"]:
        pass
    elif args[:5] == ["shell", "run-as", "io.radrower", "mktemp", "databases/.restore.XXXXXX"]:
        path = root / "databases/.restore.abc123"
        path.touch()
        print("databases/.restore.abc123")
    elif args[:2] == ["shell", "-T"]:
        content = sys.stdin.buffer.read()
        if os.environ.get("CORRUPT_TRANSFER"):
            content = b"corrupted"
        (root / "databases/.restore.abc123").write_bytes(content)
    elif args[:4] == ["exec-out", "run-as", "io.radrower", "cat"]:
        path = root / args[4]
        if not path.exists():
            sys.exit(1)
        sys.stdout.buffer.write(path.read_bytes())
    elif args[:4] == ["shell", "run-as", "io.radrower", "rm"]:
        for path in args[5:]:
            (root / path).unlink(missing_ok=True)
    elif args[:4] == ["shell", "run-as", "io.radrower", "mv"]:
        if os.environ.get("FAIL_INSTALL"):
            sys.exit(1)
        (root / args[4]).replace(root / args[5])
    else:
        print(f"Unexpected fake adb arguments: {args}", file=sys.stderr)
        sys.exit(1)


class RestoreDatabaseTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        (self.root / "phone/databases").mkdir(parents=True)
        self.phone_db = self.root / "phone/databases/workouts.db"
        self.input = self.root / "input.db"
        self.make_database(self.phone_db, "phone")
        self.make_database(self.input, "restore")
        self.env = os.environ | {
            "ADB": str(Path(__file__).resolve()),
            "FAKE_ADB_ROOT": str(self.root / "phone"),
        }

    def make_database(self, path, value, identity="same"):
        with closing(sqlite3.connect(path)) as db, db:
            db.executescript("""
                CREATE TABLE workouts (name TEXT);
                CREATE TABLE samples (id INTEGER);
                CREATE TABLE segments (id INTEGER);
                CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT);
                PRAGMA user_version=1;
            """)
            db.execute("INSERT INTO workouts VALUES (?)", (value,))
            db.execute("INSERT INTO room_master_table VALUES (42, ?)", (identity,))

    def workout(self, path):
        with closing(sqlite3.connect(path)) as db:
            return db.execute("SELECT name FROM workouts").fetchone()[0]

    def run_restore(self, *args, env=None):
        return subprocess.run(
            [str(Path(__file__).with_name("restore-db.sh")), str(self.input), *args],
            env=env or self.env, capture_output=True, text=True,
        )

    def test_restore_saves_backup_and_removes_old_sidecars(self):
        for suffix in ("-wal", "-shm"):
            Path(str(self.phone_db) + suffix).touch()
        result = self.run_restore("--yes")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.workout(self.phone_db), "restore")
        backups = list(self.root.glob("input.db.before-restore.*"))
        self.assertEqual(len(backups), 1)
        self.assertEqual(self.workout(backups[0]), "phone")
        for suffix in ("-wal", "-shm"):
            self.assertFalse(Path(str(self.phone_db) + suffix).exists())
        self.assertFalse((self.root / "phone/databases/.restore.abc123").exists())

    def test_incompatible_schema_keeps_phone_database_and_backup(self):
        with closing(sqlite3.connect(self.input)) as db, db:
            db.execute("UPDATE room_master_table SET identity_hash='different'")
        result = self.run_restore("--yes", "--serial", "phone")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("schemas differ", result.stderr)
        self.assertEqual(self.workout(self.phone_db), "phone")
        self.assertEqual(len(list(self.root.glob("input.db.before-restore.*"))), 1)

    def test_corrupted_transfer_keeps_phone_database(self):
        result = self.run_restore("--yes", env=self.env | {"CORRUPT_TRANSFER": "1"})
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("transfer failed verification", result.stderr)
        self.assertEqual(self.workout(self.phone_db), "phone")
        self.assertFalse((self.root / "phone/databases/.restore.abc123").exists())

    def test_input_wal_is_included_in_restored_snapshot(self):
        with closing(sqlite3.connect(self.input)) as db:
            db.execute("PRAGMA journal_mode=WAL")
            db.execute("UPDATE workouts SET name='in wal'")
            db.commit()
            result = self.run_restore("--yes")
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(self.workout(self.phone_db), "in wal")

    def test_failed_install_identifies_recovery_backup(self):
        result = self.run_restore("--yes", env=self.env | {"FAIL_INSTALL": "1"})
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Keep the app stopped; recovery backup:", result.stderr)
        backups = list(self.root.glob("input.db.before-restore.*"))
        self.assertEqual(len(backups), 1)
        self.assertEqual(self.workout(backups[0]), "phone")

    def test_invalid_input_and_missing_confirmation_do_not_stop_app(self):
        self.input.write_bytes(b"not sqlite")
        result = self.run_restore("--yes")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.root / "phone/stopped").exists())
        self.input.unlink()
        self.make_database(self.input, "restore")
        result = self.run_restore()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("pass --yes", result.stderr)
        self.assertFalse((self.root / "phone/stopped").exists())


if __name__ == "__main__":
    if "FAKE_ADB_ROOT" in os.environ:
        fake_adb()
    else:
        unittest.main()
