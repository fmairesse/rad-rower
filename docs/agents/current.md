# Current project snapshot

## Goal

Control and record workouts from a ProForm Sport RL over BLE. Linux experiments
with Python/Bleak are the protocol reference for the Android and web clients.

## State

- The Linux connection, telemetry, and session-control experiments have been
  exercised on the rower. The exact evidence and remaining protocol uncertainties
  are in [`protocole-ble.md`](./protocole-ble.md).
- Android has a Compose UI, a foreground BLE tracking service, Room workout
  storage, and optional Health Connect export. The current service lifecycle and
  export still need real-device validation.
- Workout metric values and the power graph label use `MetricFontFamily` from
  `Type.kt` (system monospace, no downloads), including in previews. Units retain
  the theme font. `MinutesMetricCard` displays elapsed time and pace with metric
  digits and a theme-font prime separator (`′`).
- Pause/resume request state lives in `RowerViewModel`, with request-correlated
  results from the tracking service and BLE confirmation from session telemetry.
  It survives screen recreation/navigation while those owners remain alive, but
  is not restored after process death.
- Android displays a selectable graph below the workout metrics. Regularity is
  the default; its state uses observed stroke-counter increases in a ten-second
  in-memory window. The strokes graph starts collecting on first selection and
  shows a scrolling power history and the rower's average power. The conflated
  rower state can omit intermediate updates.
- The web client is a static PWA with Web Bluetooth, local workout storage, and
  optional exports. Its real BLE connection still needs a hardware trial.
- The current Android history aggregate tests need to be run on an authorized,
  isolated emulator. Instrumented tests that require a device must not be
  declared passing based only on compilation.

## Next verification

Run the focused Android history/persistence instrumented tests on an authorized
emulator, then validate Android and web BLE behavior on the rower when suitable
hardware access is available. Do not send rower-control commands without the
user's explicit agreement.

For code navigation and commands, use [`index.md`](./index.md). Do not treat
this snapshot as a substitute for reading the relevant implementation and tests.
