# RadRower Android

The Android app displays ProForm Sport RL metrics and controls a session. It
requires Android 8.0 (API 26) or newer and targets a Pixel 3a running Android 12.
The app scans for the first device advertising as `I_RW` when first opened and
Bluetooth permission is granted; no Bluetooth identifier is stored. Turn the
rower on and disconnect other apps before opening RadRower. Each scan stops
after 12 seconds. If the initial attempt fails, use **Retry connection** to
try again. After an explicit stop or failure, reopening the app does not start
a new attempt automatically.

The home screen summarizes distance and rower-reported workout time across
completed sessions, including partial ones; unavailable measurements are
omitted and negative measurements count as zero. It shows the elapsed span
since the oldest completed session and links to the full workout history,
including interrupted sessions. The count on the history button is the number
of completed sessions. Room calculates
the totals without loading the detailed history, which is observed only while
its screen is open and the app is active. **Start workout**
requests Bluetooth permission or asks Android to turn Bluetooth on when needed,
then starts or restarts the tracking service if disconnected. While connecting,
the button is disabled and shows progress. Once connected, RadRower opens the
workout screen and sends Start only if a recent rower reading confirms the
machine is idle. If its state is unknown, active or paused, no Start command is
sent.

On Android 12 and newer, grant the nearby-devices permissions. On Android 11
and earlier, Bluetooth scanning requires location permission and may require
location services to be enabled. Bluetooth itself must also be enabled.
At launch, the app requests the applicable Bluetooth permissions, the
notification permission on Android 13 and newer, and all five Health Connect
write permissions when Health Connect is available. If notification permission
is denied, tracking can still run, but its notification and stop action may not
appear in the notification drawer. Android's active-apps screen can still stop
the app.
If Health Connect is unavailable, install or update it before exporting. A
denied Health Connect permission can be requested again when reopening the app,
or changed in Health Connect settings; local recording does not depend on it.
Debug builds declare permission to write exercise routes for the synthetic
Health Connect experiment, although the current experiment does not write a
route. Production exports do not contain routes.

A foreground service owns the Bluetooth connection and recording while the
app is in the background, including after removing it from recent apps. After a
connection is lost, it retries immediately for up to 30 seconds; Android may
limit scans. If reconnecting fails, the workout is interrupted and the service
stops. Use **Retry connection** to start a new attempt.
Stop a workout from the screen or the service notification. Both attempt to
stop the rower, complete the local workout and stop the service. If the rower
cannot confirm the command, the app reports this, but still completes the
local workout; check the rower's console. Eligible workouts are queued for
export according to the export setting. Android may terminate the process or
the user may stop it through the system, so background execution is not
guaranteed.

The screen stays awake while the connected rower reports an active session.
It can turn off normally when the session is paused or stopped, or when the
rower disconnects. The last reported session state is used until a new state
arrives or the connection is lost, even if the reading is out of date. Start,
pause and resume require a recent rower state. Metrics older than five seconds
are marked as out of date.

The protocol is based on the verified Linux experiments documented in
[`docs/protocole-ble.md`](../docs/protocole-ble.md) and the web implementation.
When a telemetry message reports resistance byte `0` (not yet configured),
Android assumes level 1. Fully unavailable telemetry and unknown nonzero
encodings are still reported as unavailable or unknown.
On 2026-11-16 the user reported a successful test of the Android app; the phone
and exact test conditions were not specified. The first matching `I_RW` is
selected, so avoid running the app near multiple machines with that name.

Workouts are saved on this device in a Room/SQLite database. Recording begins
when the rower reports an active or paused session. Metric updates and session
states are saved as timestamped samples; the summary keeps the highest
cumulative counters when the rower resets them at the end. Open **Workout
history** from the home screen or workout screen to see saved workouts, newest
first, with their start date and time, duration, distance and calories.
The rower's reported average power, average pace, calorie-rate estimate and
average heart rate are stored in the workout summary rather than in per-sample
JSON. An unavailable zero average heart rate does not replace a previous
positive reading.
Rower-reported average pace is separate from pace calculated using distance
and elapsed time.
Duration is the elapsed time reported by the rower; unavailable values are
shown as a dash. Recording,
interrupted and partial workouts remain visible with their status. A workout
still being recorded is not shown in history until it ends or is interrupted.
Use the delete icon on a history card and confirm to permanently remove the
local workout, its samples and segments. Records already written to Health
Connect are not removed. A pending export cannot start after deletion, but an
export already in progress may still write records to Health Connect.
When a workout completes with a rower-reported active duration below one
minute, it and its samples and segments are deleted rather than exported,
and a toast says **Short workout not saved**. Exactly one minute is retained.
If the duration is unavailable, the workout is retained. Interrupted workouts
are not deleted by this rule.
Average speed and pace are calculated from the rower's cumulative distance and
active elapsed time for complete workouts when both measurements are available.
Each workout also stores rowing and pause segments based on the
observed session-state transitions. A stop from active state first requests a
pause, so a short final pause may be recorded. An interrupted segment ends at
disconnection, or at the last saved sample after an unexpected shutdown.
Transition timestamps reflect when the app received the state, not the exact
instant the rower changed state.

On 2026-11-30, the pre-release database was reset to schema version 1 with
the current tables and no historical migrations. Older databases, including
the previous versions 1 through 7, are not compatible. Back up existing data
before explicitly clearing app storage or reinstalling; the app never
automatically deletes an incompatible database. Old backups require conversion
before they can be used with this schema.

After a temporary loss, the current workout is resumed only if the rower
reports an active or paused session and at least one comparable counter has
not decreased, with no comparable counter decreasing. This is a heuristic, not
proof that it is the same session. Otherwise the earlier workout is marked
interrupted. If reconnection times out, it is interrupted at disconnection.
After an unexpected process termination, unfinished workouts are marked
interrupted on the next launch. A workout first observed in progress without a preceding idle
state is marked **partial**; a session started after the app observed idle is
not partial even if its first active reading arrives a few seconds later.
No measurements are recorded during missing intervals, though distance may be
interpolated across them on export. A sudden shutdown may lose pending writes.
Storage errors are displayed on the dashboard. Android's configured app backup
behavior also applies to the database.

To make a standalone backup of the database from a connected phone, run:

```sh
android/tools/backup-db.sh ./backups/workouts.db
# If multiple devices are connected:
android/tools/backup-db.sh ./backups/workouts.db --serial DEVICE
```

The output file must not already exist. The script requires a debuggable
RadRower build and `python3`; it force-stops the app to copy the database and
its SQLite journal consistently, then validates the resulting file. Do not run
it during an active workout. The backup file contains personal workout data;
store it somewhere private.

`radrower.sqlite` is a phone backup from 2026-11-30 intended for Git. It
contains 15 workouts; only one has samples (1,996), for a 10,009 m workout.
The other 14 have no samples. It contains personal workout data, including
timestamps and measurements, and should only be shared intentionally.

### Reconstruct workout summaries from Intervals.icu

```sh
android/tools/import-intervals-csv.py export.csv /private/path/reconstructed.db
# Optionally deploy to a connected phone with an empty, compatible database:
android/tools/import-intervals-csv.py export.csv /private/path/another.db --deploy
# Add --serial DEVICE when more than one device is connected.
python3 -m unittest discover -s android/tools -p 'test_import_intervals_csv.py'
```

Run these commands from the repository root. Generation uses Python 3.10+ and
the system's `Europe/Paris` time-zone data, with no external Python packages or
phone required. Keep CSV exports, reconstructed databases and other backups
outside Git. Existing output paths are never overwritten.

The CSV must contain `id`, `Date`, `Distance`, `Moving Time`, `Avg HR`,
`Avg Power`, `Avg Speed`, `Calories`, and `Pace`. UTF-8 BOM, reordered headers
and additional columns are accepted. Missing/duplicate headers, malformed rows,
duplicate activity IDs and invalid values are rejected rather than skipped.
Dates must be local ISO timestamps in Europe/Paris; ambiguous/nonexistent
daylight-saving times are rejected. Distance is in metres, moving time in
seconds, calories in kcal, power in watts and average heart rate in integer bpm.
Only average power and heart rate may be empty among the expected numeric fields.

All imported workouts are marked completed, non-partial and already exported.
End times are reconstructed as start plus moving time, not measured elapsed
wall-clock times including pauses. Required last-sample timestamps use these
same reconstructed ends as placeholders. Speed and pace are calculated from
distance and moving time; exported `Avg Speed` and `Pace` are validated but not
used. Source activity IDs generate stable UUIDs. Missing telemetry remains
absent: there are no samples, segments or invented cadence/stroke values.

Deployment additionally requires `adb`, Bash and a debuggable RadRower build
with the matching Room schema. It asks for confirmation that no workout is
active, then uses `backup-db.sh` to save a unique `*.before-deploy-*.db` file
beside the generated database. It refuses to replace a nonempty or incompatible
phone database. After staging and verifying the bytes in private app storage,
it replaces only the workout database and removes its obsolete WAL/SHM files.
It verifies the installed bytes and leaves the application stopped. Reopen it
manually with the rower off. On failure, keep the backup path printed by the
script for recovery; do not clear application storage. Health Connect data is
not modified, and these imported workouts are not queued for export.

The **Export to Health Connect** switch in **Workout history** controls
automatic export. It is enabled by default, including after an update, and
its value is saved. When enabled, completed, non-partial workouts with a valid
time range are queued after recording ends. Disabling it cancels queued
exports and requests cancellation of exports in progress; records already
written are not removed. A workout whose export did not finish remains pending.
Re-enabling the switch queues all eligible pending workouts. The switch does
not revoke Health Connect permissions or change the launch permission flow.
**Workout history** shows whether each eligible workout is exported or pending;
other workouts are not eligible. RadRower writes an
indoor rowing exercise session, active calories when available,
one-minute distance records derived from the rower's cumulative counter, and a
timestamped power and heart-rate records when measured samples are available.
The session includes the stored rowing and pause segments; zero-duration segments are
omitted because Health Connect requires a positive duration.
Distance is linearly interpolated between saved counter readings at one-minute
boundaries during active stretches. Counter decreases and pause readings are
ignored. Distance is also interpolated across a connection gap when valid
active readings bracket it; its distribution during the gap is an assumption
and can be wrong. The final interval in a stretch can be shorter than one minute.
Only positive distance intervals are written, so sparse readings or counter
plateaus can leave some minutes without a record. The exported distance series
may differ from the stored summary total. Speed records and exercise laps are
not exported. Only active-session power and heart-rate samples are exported;
pause, missing and invalid samples are omitted. Other raw telemetry is not
exported.
RadRower does not read Health Connect data.
WorkManager persists each export independently of the app's UI, so it can run
after the app is closed and retry failures with increasing delays. Android
controls the exact execution time; force-stopping the app prevents background
execution until it is opened again. Pending eligible workouts are also queued
when the app starts if export is enabled. If permissions are missing, install or update Health Connect
and grant the required permissions; pending exports will be retried. A toast
reports success or a pending export while the app is visible. Failures are
logged, and the workout remains pending until all writes succeed. Stable client
record IDs prevent duplicate records when a partially completed export is retried.
Ordinary WorkManager tasks have a limited execution window; unusually long
exports may be stopped and retried.

Before re-exporting a workout exported with an older version, remove its old
RadRower data in Health Connect. Old distance records are not removed
automatically and would otherwise duplicate distance.

Google Fit can write back records it reads from Health Connect, duplicating
distance in exports through Health Sync. The user confirmed that revoking
Google Fit's Health Connect write permissions resolved this issue. This also
prevents Google Fit from writing its own data to Health Connect.

Health Connect must be installed and available on the device. A synthetic
export was written to Health Connect on an emulator, and the I1 synthetic
layout was viewed in Intervals.icu. Export and downstream behavior still need
validation with a real workout; local recording remains independent.

Run the opt-in synthetic Health Connect insertion test on a connected phone
from the repository root:

```sh
android/tools/run-health-sync-experiment.sh
# If multiple devices are connected:
android/tools/run-health-sync-experiment.sh --serial DEVICE
```

The test inserts a synthetic rowing session with pause segments, power samples
and individual distance records. It no longer asserts the record structure and
does not write speed samples, laps or a route. The script installs a debug
build and writes or updates the synthetic I1 records in Health Connect. On
Android 14 and newer it grants the four permissions required by the test with
`adb`; on older versions, grant them in the Health Connect app when prompted.

To force a new export of existing eligible workouts (for example to make Health
Sync import them again), give them new IDs on a phone connected with `adb`.
The script resets their export flags, backs up the database first and needs a
debug build. Reopen the app afterwards to queue the exports if the switch is enabled:

```sh
android/tools/regenerate-workout-ids.py --dry-run   # preview
android/tools/regenerate-workout-ids.py
```

Delete the old records from Health Connect (and the activity from Strava)
beforehand, otherwise they will be duplicated.

Build and run unit tests from the repository root:

```sh
android/gradlew -p android :app:assembleDebug :app:testDebugUnitTest
```

Android code is organized into Kotlin packages under `io.radrower`: shared
Bluetooth, data and UI theme code lives under `core/`; screens are grouped by
`home/`, `workout/` and `history/list/`; export and navigation have their own
packages. These are packages in the single `:app` Gradle module.

The dashboard and history observe three activity-scoped ViewModels:
`RowerViewModel` forwards actions to the service, `HistoryListViewModel` observes
the workout summary and storage errors and loads detailed history on demand,
and `ExportViewModel` coordinates export settings. The activity handles
permissions and the screen-on flag; it does not own the connection.
`RadRowerDatabase` version 1 includes the current summary
and sample columns, including average heart rate, without historical migrations.
Background service behavior and actual reconnection still require validation
on a device with the rower.

The local unit tests include the conversion of a saved workout and its
samples into Health Connect records, and ViewModel state and export behavior
with simulated dependencies. They do not write to Health Connect.
