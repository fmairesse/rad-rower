import csv
from contextlib import closing
import importlib.util
import json
from pathlib import Path
import sqlite3
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from datetime import datetime, timezone

SPEC = importlib.util.spec_from_file_location(
    "import_intervals_csv", Path(__file__).with_name("import-intervals-csv.py"),
)
assert SPEC is not None and SPEC.loader is not None
importer = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(importer)


class ImportIntervalsCsvTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.directory = Path(self.temporary.name)
        self.csv = self.directory / "input.csv"
        self.output = self.directory / "output.db"
        self.row = {
            "id": "test-activity",
            "Date": "2026-11-29T10:05:18",
            "Distance": "1000",
            "Moving Time": "300",
            "Avg HR": "125",
            "Avg Power": "200",
            "Avg Speed": "3.2",
            "Calories": "50",
            "Pace": "3.333333",
        }

    def write_csv(self, rows=None, headers=None, bom=False):
        with self.csv.open("w", encoding="utf-8-sig" if bom else "utf-8", newline="") as stream:
            writer = csv.DictWriter(stream, fieldnames=headers or importer.HEADERS, extrasaction="ignore")
            writer.writeheader()
            writer.writerows(rows if rows is not None else [self.row])

    def generate(self):
        self.write_csv()
        importer.generate_database(importer.read_workouts(self.csv), self.output)

    def test_bom_reordered_and_extra_columns(self):
        headers = ["extra", *reversed(importer.HEADERS)]
        self.write_csv(headers=headers, bom=True)
        rows = importer.read_workouts(self.csv)
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["distanceM"], 1000)

    def test_missing_and_duplicate_headers(self):
        for headers in [importer.HEADERS[:-1], [*importer.HEADERS, "Date"]]:
            with self.subTest(headers=headers):
                self.write_csv(headers=headers)
                with self.assertRaisesRegex(ValueError, "header"):
                    importer.read_workouts(self.csv)

    def test_wrong_column_count_and_empty_csv(self):
        self.write_csv()
        with self.csv.open("a") as stream:
            stream.write("too,few,columns\n")
        with self.assertRaisesRegex(ValueError, "Line 3"):
            importer.read_workouts(self.csv)
        self.write_csv(rows=[])
        with self.assertRaisesRegex(ValueError, "no workouts"):
            importer.read_workouts(self.csv)

    def test_invalid_values_identify_row_and_column(self):
        cases = [
            ("Distance", "NaN"), ("Distance", "0"), ("Moving Time", "-1"),
            ("Avg Power", "inf"), ("Avg HR", "123.5"), ("Calories", ""),
            ("Avg Speed", "bad"), ("Pace", "-5"), ("id", ""),
            ("Date", "2026-10-25T02:30:00"), ("Date", "2026-03-29T02:30:00"),
            ("Date", "2026-11-29T10:00:00Z"),
        ]
        for column, value in cases:
            with self.subTest(column=column, value=value):
                self.write_csv(rows=[self.row | {column: value}])
                with self.assertRaisesRegex(ValueError, f"Line 2, {column}"):
                    importer.read_workouts(self.csv)

    def test_duplicate_ids(self):
        self.write_csv(rows=[self.row, self.row])
        with self.assertRaisesRegex(ValueError, "Line 3, id"):
            importer.read_workouts(self.csv)

    def test_paris_dates_and_reconstructed_end_across_dst(self):
        self.write_csv(rows=[
            self.row,
            self.row | {"id": "summer", "Date": "2026-07-01T10:00:00"},
            self.row | {"id": "transition", "Date": "2026-03-29T01:59:00"},
        ])
        winter, summer, transition = importer.read_workouts(self.csv)
        self.assertEqual(
            winter["startedAtEpochMs"],
            int(datetime(2026, 11, 29, 9, 5, 18, tzinfo=timezone.utc).timestamp() * 1000),
        )
        self.assertEqual(
            summer["startedAtEpochMs"],
            int(datetime(2026, 7, 1, 8, 0, tzinfo=timezone.utc).timestamp() * 1000),
        )
        self.assertEqual(
            transition["startedAtEpochMs"],
            int(datetime(2026, 3, 29, 0, 59, tzinfo=timezone.utc).timestamp() * 1000),
        )
        self.assertEqual(
            transition["endedAtEpochMs"],
            int(datetime(2026, 3, 29, 1, 4, tzinfo=timezone.utc).timestamp() * 1000),
        )
        for workout in [winter, summer, transition]:
            self.assertEqual(workout["endedAtEpochMs"] - workout["startedAtEpochMs"], 300000)
            self.assertEqual(workout["lastSampleAtEpochMs"], workout["endedAtEpochMs"])

    def test_generated_database_and_nullable_metrics(self):
        self.write_csv(rows=[self.row, self.row | {"id": "missing", "Avg HR": "", "Avg Power": ""}])
        workouts = importer.read_workouts(self.csv)
        self.assertEqual(workouts, importer.read_workouts(self.csv))
        importer.generate_database(workouts, self.output)
        schema = json.loads(importer.SCHEMA.read_text())["database"]
        self.assertEqual(importer.inspect_database(self.output), (1, schema["identityHash"], 2))
        with closing(sqlite3.connect(self.output)) as db:
            self.assertEqual(db.execute("SELECT COUNT(*) FROM samples").fetchone()[0], 0)
            self.assertEqual(db.execute("SELECT COUNT(*) FROM segments").fetchone()[0], 0)
            columns = {row[1] for row in db.execute("PRAGMA table_info(workouts)")}
            self.assertTrue({"startedOffsetS", "endedOffsetS", "lastSampleOffsetS"}.isdisjoint(columns))
            db.row_factory = sqlite3.Row
            row = db.execute("SELECT * FROM workouts WHERE id=?", (workouts[0]["id"],)).fetchone()
            self.assertEqual((row["status"], row["partial"], row["exported"]), ("completed", 0, 1))
            self.assertEqual(row["activeMs"], 300000)
            self.assertEqual(row["averagePaceSPer500M"], 150)
            self.assertEqual(row["averageSpeedKmh"], 12)
            self.assertIsNone(row["rowerAveragePaceSPer500M"])
            self.assertIsNone(row["averageCadenceSpm"])
            self.assertEqual(db.execute("SELECT COUNT(averageHeartRateBpm) FROM workouts").fetchone()[0], 1)
            self.assertEqual(db.execute("SELECT COUNT(averagePowerW) FROM workouts").fetchone()[0], 1)
        self.assertEqual(self.output.stat().st_mode & 0o777, 0o600)

    def test_output_is_never_overwritten(self):
        self.write_csv()
        self.output.write_bytes(b"existing backup")
        with self.assertRaises(FileExistsError):
            importer.generate_database(importer.read_workouts(self.csv), self.output)
        self.assertEqual(self.output.read_bytes(), b"existing backup")

    def test_device_selection_rejects_ambiguity(self):
        result = subprocess.CompletedProcess([], 0, stdout="List of devices attached\na device\nb device\n")
        with patch.object(importer.subprocess, "run", return_value=result):
            with self.assertRaisesRegex(ValueError, "exactly one"):
                importer.select_device(None)

    def test_deploy_cancelled_before_backup(self):
        with patch.object(importer, "select_device", return_value="device"), \
                patch.object(importer, "adb") as adb, \
                patch("builtins.input", return_value="n"), \
                patch.object(importer.subprocess, "run") as run:
            with self.assertRaisesRegex(ValueError, "cancelled"):
                importer.deploy_database(self.output, None)
            run.assert_not_called()
            self.assertEqual(adb.call_count, 1)

    def test_deploy_refuses_nonempty_or_incompatible_database(self):
        for old in [(1, "identity", 1), (7, "old", 0)]:
            with self.subTest(old=old), \
                    patch.object(importer, "select_device", return_value="device"), \
                    patch.object(importer, "adb") as adb, \
                    patch("builtins.input", return_value="y"), \
                    patch.object(importer.subprocess, "run"), \
                    patch.object(importer, "inspect_database", side_effect=[old, (1, "identity", 1)]):
                with self.assertRaisesRegex(ValueError, "Refusing|Incompatible"):
                    importer.deploy_database(self.output, None)
                self.assertEqual(adb.call_count, 1)

    def test_deploy_verifies_staging_before_replacing_database(self):
        self.output.write_bytes(b"generated")
        with patch.object(importer, "select_device", return_value="device"), \
                patch.object(importer, "adb", side_effect=[b"", b"", b"corrupted", b""]) as adb, \
                patch("builtins.input", return_value="y"), \
                patch.object(importer.subprocess, "run"), \
                patch.object(importer, "inspect_database", side_effect=[(1, "same", 0), (1, "same", 1)]):
            with self.assertRaisesRegex(ValueError, "Staged database differs"):
                importer.deploy_database(self.output, None)
            self.assertFalse(any("mv" in call.args for call in adb.call_args_list))

    def test_backup_failure_prevents_staging(self):
        failure = subprocess.CalledProcessError(1, ["backup-db.sh"])
        with patch.object(importer, "select_device", return_value="device"), \
                patch.object(importer, "adb") as adb, \
                patch("builtins.input", return_value="y"), \
                patch.object(importer.subprocess, "run", side_effect=failure):
            with self.assertRaises(subprocess.CalledProcessError):
                importer.deploy_database(self.output, None)
            self.assertEqual(adb.call_count, 1)

    def test_staging_cleanup_failure_preserves_original_error(self):
        self.output.write_bytes(b"generated")
        failure = subprocess.CalledProcessError(1, ["adb"])
        with patch.object(importer, "select_device", return_value="device"), \
                patch.object(importer, "adb", side_effect=[b"", b"", b"corrupted", failure]), \
                patch("builtins.input", return_value="y"), \
                patch.object(importer.subprocess, "run"), \
                patch.object(importer, "inspect_database", side_effect=[(1, "same", 0), (1, "same", 1)]):
            with self.assertRaisesRegex(ValueError, "Staged database differs"):
                importer.deploy_database(self.output, None)

    def test_deploy_success_verifies_installed_bytes(self):
        self.output.write_bytes(b"generated")
        with patch.object(importer, "select_device", return_value="device"), \
                patch.object(importer, "adb",
                             side_effect=[b"", b"", b"generated", b"", b"", b"generated", b""]) as adb, \
                patch("builtins.input", return_value="y"), \
                patch.object(importer.subprocess, "run"), \
                patch.object(importer, "inspect_database", side_effect=[(1, "same", 0), (1, "same", 1)]):
            importer.deploy_database(self.output, None)
            self.assertTrue(any("mv" in call.args for call in adb.call_args_list))


if __name__ == "__main__":
    unittest.main()
