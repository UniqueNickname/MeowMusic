---
name: meowmusic-source-plugin
description: Use when implementing, reviewing, diagnosing, or replacing MeowMusic external metadata, artwork, audio, lyrics, recommendation, or import adapters.
---

# Source plugins

Read [INTEGRATIONS.md](../../../docs/INTEGRATIONS.md) and the existing plugin contract before implementation. Match the plugin's own language/toolchain skills only if they are relevant.

- One logical source, capability-based operations, shared authentication/client state where possible; split executable modules only when necessary.
- Use the existing versioned JSON-RPC contract. The source reports supported capabilities, provenance and actionable errors; never writes to the canonical DB.
- Respect per-capability enablement, source order, cancellation, deadlines, concurrency, retry policies, and authorized access.
- Keep media bytes out of JSON. Validate temporary file paths, sizes and types before publication.
- Automatic selection uses configured source ordering; explicit source selection must not silently fall back.
- Keep identity resolution in Core/AI. Preserve recording-version information, multilingual names and source IDs without guessing.
- Use reproducible fixtures/contract tests for success, no result, invalid response, auth, rate limits, timeouts, cancellation and incomplete data. Live tests must be isolated and use authorized material.
