# Active project decisions

Consult only when a task touches the relevant design. Verify every detail in the
current implementation and tests; this list is a short index, not a specification.

- **BLE learning path:** experiment on Linux with Bleak before changing Android
  BLE. The shared client is [`bleak/rower.py`](../../bleak/rower.py); the
  detailed QZ comparison and observed protocol are in [`protocole-ble.md`](./protocole-ble.md).
- **Rower safety:** no command that changes rower behavior without explicit
  user agreement. Keep raw observations separate from assumptions.
- **Resistance default:** Android and web treat a reported raw zero as assumed
  level 1; Linux experiments preserve the raw value. This is a user-selected
  assumption, not a measurement.
- **Local workout data:** Android uses Room; web uses IndexedDB. Recording stays
  independent of remote export. Android stores a sample row only on the first
  sample, a session-state or resistance change, a power change, a distance step
  of at least 5 m, or a stroke-count change on a power-less frame; other frames
  fill the null fields of the previous row. Older workouts keep full samples.
  Android workouts have an integer `localId` (max+1, primary key referenced by
  samples and segments) and a UUID `remoteId` that only remote exports use,
  such as Health Connect client record ids. See
  [`RadRowerDatabase.kt`](../../android/app/src/main/java/io/radrower/core/data/RadRowerDatabase.kt),
  [`WorkoutRecorder.kt`](../../android/app/src/main/java/io/radrower/workout/WorkoutRecorder.kt),
  [`sessions.js`](../../web/sessions.js), and their tests.
- **Android BLE ownership:** the foreground service owns the rower connection
  and coordinates recording. See
  [`RowerService.kt`](../../android/app/src/main/java/io/radrower/workout/service/RowerService.kt)
  and
  [`RowerTracking.kt`](../../android/app/src/main/java/io/radrower/workout/RowerTracking.kt);
  validate lifecycle behavior on a device.
- **Android database:** Room version 4 re-keys samples and segments on the
  integer workout `localId`; version 3 dropped the redundant samples workout ID
  index. The version 1 migration supports the committed
  schema and the later version 1 schema already matching version 2. Other
  version 1 identities are rejected; there is no destructive migration
  fallback. Never clear or replace user data automatically.
- **Health Connect:** eligible completed workouts are exported in the background
  when the export setting is enabled. Local recordings remain available if
  permissions or export fail. See
  [`HealthConnectExport.kt`](../../android/app/src/main/java/io/radrower/export/healthconnect/HealthConnectExport.kt)
  and the export package.
- **Browser credentials:** optional export credentials must not be persisted in
  browser storage or embedded as secrets in client code. Check the current
  integration and tests before changing authorization or upload behavior.
