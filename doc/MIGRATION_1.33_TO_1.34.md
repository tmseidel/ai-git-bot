# Migration Guide: AI-Git-Bot 1.33 → 1.34

> **Target audience:** operators upgrading an existing 1.33.x deployment to the 1.34.0
> release, and contributors building AI-Git-Bot from source.

## Java 25 is required

From 1.34 on, AI-Git-Bot is compiled for **Java 25** (previously Java 21).

| Who | What to do |
|---|---|
| Docker image users | Nothing. The image now runs on `eclipse-temurin:25-jre-noble` and still uses Ubuntu 24.04 (Noble), so the OS packages are unchanged. |
| Images built `FROM tmseidel/ai-git-bot` | Rebuild. The `java` in your image is now Java 25. |
| Running the JAR directly (`java -jar`) | Upgrade the JVM to 25 first. Older JVMs fail at startup with `UnsupportedClassVersionError` (class file version 69). |
| Building from source | Use JDK 25 and Maven 3.9+. The Maven enforcer rule rejects older JDKs. See [Local Development](LOCAL_DEVELOPMENT.md#prerequisites). |

## The `rg` search tool needs the ripgrep binary

The agents' `rg` search tool now runs the real [ripgrep](https://github.com/BurntSushi/ripgrep) instead of a Java
reimplementation. Large repositories are searched in a fraction of the time.

| Who | What to do |
|---|---|
| Docker image users | Nothing. The image ships ripgrep 16.0.0 for amd64 and arm64. |
| Images built `FROM tmseidel/ai-git-bot` | Nothing, unless you remove `/usr/bin/rg`. |
| Running the JAR directly (`java -jar`) | Install ripgrep (`apt install ripgrep`, `brew install ripgrep`, …) so that `rg` is on the `PATH` of the bot's process. Without it, every `rg` call returns an error saying that ripgrep is not installed. |

The tool's output now looks like ripgrep's own in a terminal: each file's path once as a heading, then its
`line:text` matches, with a blank line between files. A file with more matches than are shown is headed
`path (showing 5 of 5+)`. The tool also accepts more ripgrep flags. Custom prompts that relied on the old
`path:line: text` format may need adjusting.
