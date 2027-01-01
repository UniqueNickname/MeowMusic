---
name: meowmusic-android
description: Use for Kotlin, Jetpack Compose, Android Media3, background playback and caching, Android navigation, profiling, or Android tests.
---

# Android client

Read [CLIENTS.md](../../../docs/CLIENTS.md). Build native Compose/Media3 features using pinned Android dependencies. Do not transplant desktop/web layouts or implement server-owned business rules.

Choose official Google skills as applicable, installing by name if needed:

- Compose performance/layout: `jetpack-compose-performance`, `adaptive`, `edge-to-edge`.
- Navigation: `navigation-3` (only when compatible with the project's pinned navigation stack).
- Profiling and responsiveness: `anr-audit-and-fix`, `bitmap-memory-analyzer`, `android-profiler`.
- Test configuration: `testing-setup`.

For Media3 behavior, permissions, service lifecycle and SDK changes use the official Android documentation matching the pinned versions; do not infer APIs from unrelated skills. Preserve background playback, offline cache, Connect and event idempotency. Validate relevant device behavior, not just successful compilation.
