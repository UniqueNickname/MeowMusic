---
name: meowmusic-architecture
description: Use for MeowMusic server boundaries, catalog identity, persistence, synchronization, API changes, playback sessions, or cross-component design decisions.
---

# MeowMusic architecture

Read [ARCHITECTURE.md](../../../docs/ARCHITECTURE.md), then only the applicable [CATALOG.md](../../../docs/CATALOG.md) or [CLIENTS.md](../../../docs/CLIENTS.md). These are the authoritative requirements; this skill is a review lens, not a duplicate spec.

- Preserve the Navidrome/Go foundation, canonical MeowMusic IDs and clear ownership of user data.
- Never make stored catalog reads wait for external APIs or AI. Persist and update data asynchronously.
- Keep source observations, canonical entities and media assets separate. Identity mappings and AI decisions are persistent and reversible.
- For new ambiguous matches, stage data until AI resolves it; do not introduce heuristic merge fallbacks.
- Keep REST/event and plugin contracts language-independent and versioned. Do not duplicate business logic in clients.
- Prefer an in-process server module over a new service unless isolation or independent runtimes justify it.
- Validate migrations, cancellation, idempotency, failure recovery and affected contracts. Do not turn routine work into unrelated rewrites.
