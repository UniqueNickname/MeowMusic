---
name: meowmusic-blood
description: Use for .blood code, Bloodify porting, compiler/package diagnostics, Windows integration, or Blood-based plugins.
---

# Blood toolchain

Always ground implementation in the official Blood skill matching the installed compiler. Run `blood --version`; check the toolchain's bundled SKILL.md first.

- Windows default toolchain location: `%LOCALAPPDATA%/Programs/Blood/share/blood/skill/SKILL.md`.
- Unix versioned installs may use `~/.blood/toolchains/v<version>/share/skill/SKILL.md`.
- For other installations, inspect the installed toolchain/share directory. If unavailable, use the matching tag's `skills/blood/SKILL.md` and its references from https://github.com/anomalyco/blood, never the dev branch as a substitute for matching installed APIs.

Do not pin a separate copy of the evolving Blood standard library or documentation. Verify symbols and packages using the installed compiler and official skill before implementing helpers.

For Windows client work, read [CLIENTS.md](../../../docs/CLIENTS.md). Reuse appropriate Bloodify code, keep MeowMusic API integration independent of Spotify, and verify Windows-specific rendering, audio output, media controls, credentials and build behavior. Do not assume macOS-specific code already works on Windows. Use the actual toolchain's checks/tests, and report missing platform capabilities clearly.
