# RadRower Android

Android app for viewing and controlling a ProForm Sport RL rower over Bluetooth LE.

- Requires Android 8.0 (API 26) or newer.
- Turn on the rower, enable Bluetooth, and grant the requested nearby-device permissions.
- Workouts are stored locally; Health Connect export is optional.
- Build and run unit tests from the repository root:

  ```sh
  android/gradlew -p android :app:assembleDebug :app:testDebugUnitTest
  ```

- Real-device BLE, foreground-service, and export behavior still require validation.
