---
name: meowmusic-server-go
description: Use for Navidrome and Go server development, concurrent tasks, SQLite, errors, profiling, API security, and server tests.
---

# Navidrome / Go

Read [ARCHITECTURE.md](../../../docs/ARCHITECTURE.md). Follow Navidrome's own AGENTS.md, package conventions and pinned Go module dependencies where applicable.

For Go implementation, load the vendored `golang-how-to` coordinator and the relevant pinned skills: `golang-concurrency`, `golang-context`, `golang-database`, `golang-error-handling`, `golang-testing`, `golang-security`, `golang-observability`, `golang-performance`. Read only the required skill files and relevant references. If the coordinator suggests a skill not vendored here, use the project's conventions or ask before adding dependencies.

Keep goroutine lifetime, cancellation, database ownership/transactions and error handling explicit. Prefer reusing Navidrome's supported infrastructure over adding duplicate mechanisms. Check realistic failures and concurrency; run affected unit/contract tests and relevant race/static checks on the target toolchain.
