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

## One glob syntax for every file pattern

File patterns used to be matched by four different implementations, which disagreed on what
`*`, `**/` and a pattern without `/` mean. All of them now follow the `.gitignore` rules, plus
`{a,b}` alternatives. See [Glob patterns](GLOB_PATTERNS.md). Branch filters are unchanged.

What matches differently now:

| Setting | Before | From 1.34 |
|---|---|---|
| Agent `find` | `*` also crossed `/` (`src/*.java` found `src/main/A.java`) | `*` stays in one directory, as in ripgrep's `-g`; use `src/**/*.java` |
| README Sync / i18n Coverage included file patterns | case-insensitive; a pattern without `/` matched only at the root | case-sensitive; a pattern without `/` matches at any depth (`README.md` now also selects `module/README.md`) |
| README Sync default | `README.md, README.*.md, …` | `/README.md, /README.*.md, …` (still the root README only) |
| Lesson `paths:` | `*.java` matched only root files; `src/**/*.java` missed `src/A.java`; a leading `/` was refused | `*.java` matches at any depth; `src/**/*.java` includes `src/A.java`; `/pom.xml` anchors at the root |
| File-transfer allowed paths | `*.jpg` allowed only root files | `*.jpg` allows any depth; anchor with `/*.jpg` or `inputs/*.jpg` |
| PR Review excluded file patterns | `**/generated/**` missed a root `generated/` directory | it matches at the root too |

New everywhere: a later `!pattern` takes paths out again (`assets/**, !assets/private/**`), and a
comma inside `{…}` no longer splits a comma-separated setting. As in `.gitignore`, a list of only
`!` patterns selects nothing.

What to check:

- **README Sync / i18n Coverage:** if a saved pattern without `/` was meant for the root only,
  prefix it with `/`. Fix its case if it relied on case-insensitive matching.
- **File transfer:** if `AGENT_FILE_TRANSFER_DOWNLOAD_ALLOWED_PATHS` or
  `AGENT_FILE_TRANSFER_UPLOAD_ALLOWED_PATHS` has a pattern without `/` (such as `*.png`), it now
  allows that file name in every directory. Anchor it (`/*.png`, `inputs/*.png`) if that is too
  wide.
- **Lessons:** an active lesson whose patterns have no `/` (such as `*.java`) now applies to
  matching files at any depth.
- Patterns that are now invalid (an unclosed `[` or `{`, a stray `}`) are ignored with a warning
  in the log.

## Webhook events, scheduled jobs and HTTP requests run on virtual threads

From 1.34, webhook events, scheduled jobs and HTTP requests run on Java virtual threads
(`VIRTUAL_THREADS_ENABLED`, default `true`). A burst of events no longer waits for one of
Spring Boot's 8 async threads: every event starts its workflow right away, and only the AI
integration's [parallel worker limit](USER_GUIDE.md#parallel-worker-limit) holds it back. See
[Concurrency](DEPLOYMENT.md#concurrency-optional).

| Who | What to do |
|---|---|
| Everyone | Check the parallel worker limit of your AI integrations. At its default `0` nothing caps how many workflows run at once, so a burst of events reaches the database and the AI provider in full. |
| Deployments that tuned the async thread pool (`SPRING_TASK_EXECUTION_POOL_*`) | These settings no longer apply. Set `VIRTUAL_THREADS_ENABLED=false` to keep Spring Boot's thread pools. |
