# RadRower project instructions

- Communicate with the user in French; explain BLE concepts and proceed in small, verifiable steps.
- Write code and code comments in English. Keep human-facing documentation in English.
- Start with [docs/contexte.md](../docs/contexte.md). Use [docs/agents/index.md](../docs/agents/index.md) to find only the agent notes relevant to the task.
- Read [docs/agents/protocole-ble.md](../docs/agents/protocole-ble.md) for BLE work and [docs/agents/decisions.md](../docs/agents/decisions.md) when a recorded design choice matters.
- Treat implementation and tests as authoritative. Notes distinguish observed facts, hypotheses, and external information; verify them against current code.
- Never invent rower services, UUIDs, payloads, or commands. Do not send a command that changes the rower's behavior without the user's explicit agreement.
- Keep secrets, personal workout data, and hardware identifiers out of Git.
- After a significant verified change, update [docs/agents/current.md](../docs/agents/current.md) only if it helps a future task.
- Keep human README files short: purpose, prerequisites, quick start, and essential test command only. Put agent guidance in `docs/agents/`; do not duplicate code, protocol details, implementation history, or exhaustive usage notes in a README.
- Do not create commits or branches unless asked. When asked to commit, use a concise English Conventional Commit subject and include the Copilot co-author trailer.
