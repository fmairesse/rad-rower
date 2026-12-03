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

```sh
android/gradlew -p android :app:assembleDebug :app:testDebugUnitTest
node --experimental-default-type=module --test web/*.test.js
```

Human README files are for a quick orientation, not project memory: keep each
under 20 lines and limit it to purpose, prerequisites, quick start, and essential
tests. Put durable agent guidance here and link to code/tests; do not add protocol
dumps, implementation detail, status history, or copied source explanations to
README files.
