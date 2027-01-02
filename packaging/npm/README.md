# `@qualityos/cli`

Global thin CLI launcher for **QualityOS** (`qos-agent` / `qos`), matching the Codex / Claude Code install & auto-update experience.

```bash
npm install -g @qualityos/cli
qos-agent --version
qos doctor
qos serve --open
qos upgrade
```

- Automatically downloads the SHA-256 verified release JAR from GitHub Releases into `~/.qualityos-cli/lib/releases/`.
- Supports atomic, lock-free upgrades and `--rollback` on Windows, macOS, and Linux.
- Prefers a bundled `jlink` JRE (`~/.qualityos-cli/runtime`) when present, falling back to `JAVA_HOME` / system Java 21+.
