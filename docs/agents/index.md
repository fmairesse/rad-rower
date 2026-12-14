# Agent reference

Do not load every note by default. Begin with [`current.md`](./current.md), then
open only the task-relevant reference. Follow links into source and tests instead
of copying implementation detail into these notes.

- [`decisions.md`](./decisions.md): active design constraints and code pointers.
- [`database-migration.md`](./database-migration.md): offline Room v1 migration and recovery.
- [`protocole-ble.md`](./protocole-ble.md): detailed BLE observations, hypotheses, and validation limits.
- [`ideas.md`](./ideas.md): unapproved backlog ideas; read only when asked about future work.
- Android: [Kotlin sources](../../android/app/src/main/java/io/radrower/) and [unit tests](../../android/app/src/test/) / [instrumented tests](../../android/app/src/androidTest/).
- Web: [modules and tests](../../web/); `*.test.js` covers protocol, storage, and exports.
- Linux BLE experiments: [scripts](../../bleak/) and shared connection/protocol code in [`rower.py`](../../bleak/rower.py).

Use the narrowest relevant test. From the repository root:

Do not add tests that assert layout geometry, such as exact positions, sizes, or
alignment. Use previews to inspect layout changes; test UI behavior instead.

```sh
android/gradlew -p android :app:assembleDebug :app:testDebugUnitTest
node --experimental-default-type=module --test web/*.test.js
```

For instrumented tests on an explicitly authorized phone, preserve the
installed `io.radrower` app and its data. Review the selected tests first: an
isolated package does not isolate device-wide effects, exports, or BLE commands.
Do not run commands that change the rower's behavior without explicit agreement.
Use the isolated debug build and install its APKs manually instead of using a
Gradle connected-test task that may replace or uninstall packages:

```sh
android/gradlew -p android --init-script tools/android-isolated-test.gradle :app:assembleDebug :app:assembleDebugAndroidTest
```

Before installing, check `android/app/build/outputs/apk/debug/output-metadata.json`
and `android/app/build/outputs/apk/androidTest/debug/output-metadata.json` for
the application IDs `io.radrower.isolateduitest` and
`io.radrower.isolateduitest.test`. Verify that
`android/app/build/intermediates/packaged_manifests/debugAndroidTest/processDebugAndroidTestManifest/AndroidManifest.xml`
targets `io.radrower.isolateduitest`. Check that the isolated package names are
unused or belong to this project's test builds. Select the authorized device
explicitly if multiple devices are connected. Then install only those APKs and
run the narrowest relevant tests:

```sh
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb install -r -t android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class io.radrower.RowerScreenTest io.radrower.isolateduitest.test/androidx.test.runner.AndroidJUnitRunner
```

Check the instrumentation output for `OK` or failures; the ADB exit status alone
does not establish success. Do not uninstall, clear data, or update the original
app. If installing the isolated APKs fails, do not uninstall packages to bypass
the failure. The isolated packages remain installed unless their removal is
authorized. Afterward, rebuild without the init script if normal debug APKs are
needed; both builds use the same local output paths.

Human README files are for a quick orientation, not project memory: keep each
under 20 lines and limit it to purpose, prerequisites, quick start, and essential
tests. Put durable agent guidance here and link to code/tests; do not add protocol
dumps, implementation detail, status history, or copied source explanations to
README files.
