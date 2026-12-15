# CVE Impact

> Workflow key: **`cve-impact`** · Opt-in per bot · Category `SECURITY`.

## The problem it solves

For every pull request, the workflow answers one question: **does this
change make the software affected by a currently known vulnerability, or
mitigate one?**

The vulnerability list changes every day, and a code change can make a
vulnerability relevant that was already there: new code can start calling the
vulnerable part of a dependency without touching the dependency itself. So
what counts is the changed code in relation to the **current** vulnerability
list of the PR's head commit — not a comparison of two lists.

The bot does **not** scan. Your repository's own CI scans the PR's head
commit with the scanner you already use (Trivy, Grype, osv-scanner, Snyk, …)
and uploads the report to the bot. Versions, vulnerability IDs and severities
always come from the scanner; the bot stores every scan as structured data,
per commit and branch, and an AI step judges from the code whether the change
affects or mitigates the findings that are related to it.

## How it works

```text
PR opened / updated (every code change)
   │
   ▼
cve-impact ──(1) dispatch──▶ CI job (cve-scan.yml, from the default branch)
   │ run = WAITING_DEPLOY      checks out head_sha, scans it once
   │◀──(2) POST report ────────┘
   ▼
(3) import → security_scans / vulnerabilities / vulnerability_occurrences
(4) candidates: findings whose ecosystem's source or manifest files the PR changes
(5) AI: candidates vs. the PR's changes → verdicts in cve_impact_entries
(6) PR comment: the head commit's absolute figures and the verdicts
```

Every run — each PR update and each `@bot cve-impact` — dispatches the CI job
and scans anew, also when the commit was scanned before: the scanner's
vulnerability database changes daily.

While it waits for CI, the run does **not** hold the bot's AI concurrency
slot, so the bot's other workflows keep running; step 5 takes the slot only
for its agent call.

### Verdicts

| Verdict | Meaning |
|---|---|
| `AFFECTED_BY_CHANGE` | The change adds a call path into the vulnerable component, enables the affected feature, removes a mitigation, or adds the dependency / moves it into a vulnerable version |
| `MITIGATED_BY_CHANGE` | The change removes the call path or adds an effective mitigation |
| `NOT_AFFECTED` | The change does not alter the exposure (counted only) |
| `NEEDS_HUMAN` | AI verdict without valid evidence, or a candidate the AI could not assess (failure, budget) |
| `NOT_ANALYSED` | A candidate beyond `maxAiFindings`, never given to the AI (counted only) |

Findings that are not candidates get no verdict; they appear only in the
absolute figures of the comment.

### The AI step

It runs on every PR and cannot be switched off: there is no change for which
the relation of the changed code to the current vulnerability list does not
need checking.

1. **Candidates.** A finding of the head scan is a candidate when the PR
   changes a source file of the package's ecosystem (`.java`/`.kt` for Maven,
   `.js`/`.ts` for npm, `.py`, `.go`, `.rs`, …) or a manifest of that
   ecosystem (`pom.xml`, `package.json`, lock files, …). A code change does
   not have to touch the package's imports: new code can reach the vulnerable
   component through code that already uses it. Changed import lines and
   manifest lines that name the package are passed to the agent as hints.
   Candidates are ordered by severity, those with hints first; at most
   `maxAiFindings` are assessed, the rest are only counted as "not assessed"
   in the comment. Findings of ecosystems the PR does not touch (e.g.
   npm findings in a Java-only PR) are not candidates.
2. **Agent.** The agent works on a read-only checkout of the PR head with the
   bot's read-only tools plus three of its own: `cve-impact-candidates`,
   `cve-impact-verdict` and `cve-impact-complete`. It can only judge the
   candidates it was given, with one of the four verdicts. Candidates the
   change does not touch — usually most of them — it dismisses several at a
   time (`items` with `NOT_AFFECTED`), each with its own short reasoning; they
   are only counted in the comment, and the reasoning shows on the
   [Security page](USER_GUIDE.md#security).
3. **Evidence.** `AFFECTED_BY_CHANGE` and `MITIGATED_BY_CHANGE` need at least
   one location `{path, line, side}` that exists: a line of the head checkout
   (`HEAD`), or a line of the file at the PR's base commit (`BASE`, for
   removed code). Without one the verdict is stored as `NEEDS_HUMAN`. The
   comment shows the reasoning and the verified locations below the table.
4. **Failures.** Candidates without a verdict — budget exhausted, AI request
   failed, checkout failed — stay `NEEDS_HUMAN` with the reason. The run
   itself does not fail because of this step.

### Example comment

```text
🛡️ CVE impact
PR #42 · trivy 0.77.0 · feature/import @ 9f1c2d0 ✓ · O1234
Vulnerabilities in this commit: 67 findings (critical 2 · high 21 · medium 30 · low 14)

Affected by this change (1)
| O1234-V1 | CVE-2020-36518 | HIGH | com.fasterxml.jackson.core:jackson-databind | 2.12.5 | pom.xml |
- O1234-V1 (AI): The new import endpoint parses untrusted, deeply nested JSON — ImportController.java:88

Mitigated by this change (1)
| O1234-V2 | CVE-2022-1471 | HIGH | org.yaml:snakeyaml | 1.33 | pom.xml |
- O1234-V2 (AI): The only Yaml.load call was deleted — Config.java:12 (base)

Not affected by this change: 21 assessed findings.
```

Without a verdict that needs attention the bot posts no comment, unless
`commentWhenUnaffected` is on.

## Setup

### 1. Create a `CI_ACTION_CVE_REPORT` deployment target

*System settings → Deployment targets → New*, strategy
`CI_ACTION_CVE_REPORT`, timeout `900` seconds, config:

```json
{
  "workflowRef": "cve-scan.yml",
  "pollIntervalSeconds": 15,
  "inputs": {
    "head_sha":   "{headSha}",
    "head_ref":   "{headRef}",
    "pr_number":  "{prNumber}",
    "report_url": "{reportUploadUrl}",
    "status_url": "{callbackUrl}"
  }
}
```

- `refTemplate` defaults to `refs/heads/{defaultBranch}`: the job definition
  comes from trusted code, not from the PR. Pointing it at the PR branch
  (`{headRef}`, `{branch}`, `refs/pull/…`) is accepted but shows a warning.
- Placeholders: `{headSha}`, `{headRef}`, `{defaultBranch}`,
  `{reportUploadUrl}`, plus the `CI_ACTION` ones (`{prNumber}`, `{sha}`,
  `{branch}`, `{repoOwner}`, `{repoName}`, `{runId}`, `{callbackUrl}`,
  `{callbackSecret}`). Unknown placeholders and a config that never passes
  `{reportUploadUrl}` are rejected on save.
- Providers: GitHub Actions, Gitea Actions ≥ 1.21, GitLab CI and Bitbucket
  Pipelines, as for [`CI_ACTION`](PR_WORKFLOWS_CI_ACTIONS.md). Azure DevOps
  cannot dispatch; there the workflow skips with a comment.

### 2. Add the scan job to the default branch

Example for GitHub / Gitea Actions with Trivy (`.github/workflows/cve-scan.yml`
or `.gitea/workflows/cve-scan.yml`). The job scans the head commit and
**uploads the report back to the bot** at `report_url`. Without the upload
the run waits until the target's timeout.

The job needs only `git`, `curl`, `jq` and Trivy; neither the bot nor Trivy needs a
JDK or a build tool. Projects with a `pom.xml` need one addition, see
[Maven projects](#maven-projects).

```yaml
name: cve-scan
on:
  workflow_dispatch:
    inputs:
      head_sha:   { required: true }
      head_ref:   { required: false }
      pr_number:  { required: false }
      report_url: { required: true }   # https://<bot>/api/workflow-report/<runId>/<secret>
      status_url: { required: true }   # https://<bot>/api/workflow-callback/<runId>/<secret>

jobs:
  scan:
    runs-on: ubuntu-latest
    steps:
      # Both URLs carry the run secret: keep them out of the log. They are read from the event
      # file, not written as ${{ inputs.* }} or step env: the runner prints a step's script and
      # env in the log before ::add-mask:: takes effect. Later steps see them only as ***.
      - name: Mask bot URLs
        run: |
          report_url=$(jq -r '.inputs.report_url' "$GITHUB_EVENT_PATH")
          status_url=$(jq -r '.inputs.status_url' "$GITHUB_EVENT_PATH")
          echo "::add-mask::$report_url"
          echo "::add-mask::$status_url"
          echo "REPORT_URL=$report_url" >> "$GITHUB_ENV"
          echo "STATUS_URL=$status_url" >> "$GITHUB_ENV"

      # The head commit of a fork PR is not on a branch of this repository: check it out by SHA.
      - uses: actions/checkout@v7
        with:
          ref: ${{ inputs.head_sha }}
          path: head

      # Pinned release asset, verified against its SHA-256; bump version and checksum together.
      - name: Install Trivy
        env:
          TRIVY_VERSION: 0.77.0
          TRIVY_SHA256: c9504e6ff8184b91e8e7266c84ad8538f76347f1e5488e07cb083855883cd9a6
        run: |
          set -eux
          curl -fsSL -o "$RUNNER_TEMP/trivy.tar.gz" \
              "https://github.com/aquasecurity/trivy/releases/download/v${TRIVY_VERSION}/trivy_${TRIVY_VERSION}_Linux-64bit.tar.gz"
          echo "${TRIVY_SHA256}  $RUNNER_TEMP/trivy.tar.gz" | sha256sum -c -
          # No sudo: job containers (e.g. Gitea's act runner) often lack it.
          mkdir -p "$RUNNER_TEMP/bin"
          tar -xzf "$RUNNER_TEMP/trivy.tar.gz" -C "$RUNNER_TEMP/bin" trivy
          echo "$RUNNER_TEMP/bin" >> "$GITHUB_PATH"
          "$RUNNER_TEMP/bin/trivy" --version

      # Trivy downloads its ~140 MB vulnerability DB on every fresh runner; keep it between runs.
      # One key per day: at most one new cache entry a day, and Trivy updates an older DB itself.
      - name: Cache key
        id: trivy-cache
        run: echo "day=$(date -u +%Y-%m-%d)" >> "$GITHUB_OUTPUT"
      - uses: actions/cache@v4
        with:
          path: ~/.cache/trivy
          key: cve-scan-trivy-${{ steps.trivy-cache.outputs.day }}
          restore-keys: cve-scan-trivy-

      # Filesystem mode only: the PR's build is never executed.
      - name: Scan
        run: trivy fs --scanners vuln --format sarif --output /tmp/scan.sarif "$PWD/head"

      # Send the report back to the bot. The run continues once it is stored.
      - name: Upload report to the bot
        run: |
          curl -fsS -X POST "$REPORT_URL?basePath=$PWD/head" \
               -H "Content-Type: application/sarif+json" \
               --data-binary @/tmp/scan.sarif

      # Any failed step ends the bot's run at once with this message instead of a timeout.
      - name: Report failure to the bot
        if: failure()
        run: |
          curl -fsS -X POST "$STATUS_URL" \
               -H "Content-Type: application/json" \
               -d '{"status":"FAILED","errorMessage":"cve-scan job failed"}'
```

`actions/cache` needs the runner's cache service. On Gitea, enable it in the
act_runner's `config.yaml` (`cache: enabled: true`) and restart the runner;
without it the step only logs "Cache action is only supported on GHES version
>= 3.5" and caches nothing. A cache is saved only when the job succeeds.

The bot answers the upload with:

- `202` and `{"scanId": …, "findings": n}`: the report is stored.
- `200`: the same report was already stored, for example by a retried step.
  Repeating an upload is safe.
- `4xx`: the upload was rejected (see [Upload endpoint](#upload-endpoint)).
  `curl -f` then fails the step, and the failure step tells the bot.

No success callback is needed: the upload wakes the run.

To sign the upload, pass the secret as an extra input
`"callback_secret": "{callbackSecret}"`, read and mask it in the first step
like the URLs (`CALLBACK_SECRET`), and add the HMAC-SHA256 of the body as a
header:

```bash
sig=$(openssl dgst -sha256 -hmac "$CALLBACK_SECRET" -r /tmp/scan.sarif | cut -d' ' -f1)
curl -fsS -X POST "$REPORT_URL?basePath=$PWD/head" \
     -H "Content-Type: application/sarif+json" \
     -H "X-AI-Bot-Signature: sha256=$sig" \
     --data-binary @/tmp/scan.sarif
```

Pass `basePath` (the directory the scanner ran in) whenever the scanner writes
absolute paths (osv-scanner, Grype CycloneDX): the bot strips it so the
locations are repository-relative. Without it the bot strips the directory
common to all paths of the report.

### Maven projects

For a `pom.xml`, Trivy needs the parent POMs and BOMs (for example the Spring
Boot parent) to know the dependency versions. It looks in `~/.m2/repository`
first and downloads what is missing from Maven Central. On a fresh runner that
is hundreds of POMs per scan, and Maven Central soon blocks the runner's IP
address for a while:

```text
FATAL  Error  remote Maven repositories returned 429 Too Many Requests for: …
The repositories block all subsequent requests from this IP until the block clears.
```

Once blocked, Maven Central names the block's length in `Retry-After` (often
1800 s), and every request from the runner fails until then, whatever you
change. Projects without a `pom.xml` (npm, Go, Python, … lockfiles) are not
affected. For Maven projects, pick one of these.

#### Option 1: a Maven mirror (recommended)

If you run a repository proxy (Nexus, Artifactory, Reposilite, …), let Trivy
fetch the POMs from it instead of Maven Central. The job still needs nothing
but Trivy (0.73 or newer). Store the proxy URL as the repository or
organisation secret `MAVEN_MIRROR_URL` and replace the scan step. Use a secret
rather than a variable: a proxy reachable from the internet should require a
read-only token, and Trivy's config file takes it only inside the URL
(`https://<token-name>:<token-secret>@maven-mirror.example.com/releases/`).
GitHub masks the secret in the job log.

```yaml
      # Written by the job, not read from the repository: the PR cannot redirect it.
      - name: Configure Trivy's Maven mirror
        env:
          MAVEN_MIRROR_URL: ${{ secrets.MAVEN_MIRROR_URL }}
        run: |
          cat > /tmp/trivy.yaml <<EOF
          scan:
            maven:
              mirrors:
                - source: https://repo.maven.apache.org/maven2/
                  targets:
                    - $MAVEN_MIRROR_URL
          EOF
      - name: Scan
        run: trivy fs --config /tmp/trivy.yaml --scanners vuln --format sarif --output /tmp/scan.sarif "$PWD/head"
```

The local test stack (`systemtest/docker-compose-local-gitea.yml`) includes
such a proxy: a Reposilite container whose `releases` repository proxies Maven
Central and keeps what it fetched. Job containers reach it on `gitea-net`, so
set `MAVEN_MIRROR_URL` to `http://reposilite:8080/releases/`. Its settings come
from `systemtest/reposilite/configuration.shared.json`; the dashboard is on
http://localhost:8085.

A proxy for GitHub-hosted runners has to be reachable from the internet, and
the runners' IP addresses change, so an IP allowlist does not work. Do not run
it as an open proxy: anyone could then use it, and the many requests would get
its own IP blocked by Maven Central. A Reposilite set up for this:

- the `releases` repository has `"visibility": "PRIVATE"`, and the job uses a
  token that may only read it (Reposilite console: `token-generate ci`, then
  `route-add ci /releases read`);
- `bruteForceProtection` is enabled, and `web.forwardedIp` is set to
  `X-Forwarded-For` so the ban hits the client and not the reverse proxy;
- Reposilite itself listens on localhost only. A reverse proxy with TLS (e.g.
  Caddy) forwards only `GET` and `HEAD` requests on `/releases/*` and answers
  everything else, including the dashboard and the REST API, with 404. The
  dashboard is then reached through an SSH tunnel.

Instead of the config file, Trivy also reads a `<mirror>` with a matching
`<server>` entry (the credentials) from `~/.m2/settings.xml`.

#### Option 2: fill a cached `~/.m2` with Maven

Without a proxy, let Maven download the default branch's POMs once and keep
them in the cache; the scan of the head commit then downloads only what the PR
adds. This is the only setup that needs a JDK and Maven. Insert these steps
before **Scan**:

```yaml
      # The default branch the job was dispatched from: merged, trusted code.
      - uses: actions/checkout@v7
        with:
          path: trusted
      - uses: actions/cache@v4
        with:
          path: ~/.m2/repository
          key: cve-scan-m2-${{ github.sha }}
          restore-keys: cve-scan-m2-
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: '21' }   # your project's Java version
      # setup-java installs no Maven, and runner images (e.g. Gitea's act runner) often lack it.
      # Downloaded from archive.apache.org, not Maven Central (which may be blocking the runner).
      - name: Install Maven
        run: |
          if ! command -v mvn >/dev/null; then
            curl -fsSL https://archive.apache.org/dist/maven/maven-3/3.9.11/binaries/apache-maven-3.9.11-bin.tar.gz \
              | tar -xz -C /opt
            echo /opt/apache-maven-3.9.11/bin >> "$GITHUB_PATH"
          fi
      # Multi-module projects: `install -DskipTests`.
      - name: Fill the Maven cache from the default branch
        continue-on-error: true
        run: mvn -B -q -f trusted/pom.xml dependency:resolve
```

The cache fills only once a job succeeds, and the fill itself downloads from
Maven Central: while the runner is blocked, wait for `Retry-After` to pass
before the first run.

Never run Maven on the head commit: a PR can change `pom.xml` or
`.mvn/extensions.xml` so that Maven runs the PR's code with the job's
permissions.

Do not use `--offline-scan` instead. It stops all Maven requests, but Trivy
then skips every dependency whose version comes from a POM it cannot find;
for a Spring Boot project without a filled `~/.m2` that is most of them, and
the scan would miss real vulnerabilities.

### 3. Enable the workflow

Tick **CVE Impact** in the workflow configuration and select the target in
**CVE report target** — the dropdown lists only `CI_ACTION_CVE_REPORT`
targets. A bot can run `cve-impact` (its own target) next to `e2e-test` (the
bot's deployment target); each dispatches its own CI job.

| Parameter | Default | Meaning |
|---|---|---|
| `cveReportTarget` | — (required) | The `CI_ACTION_CVE_REPORT` target |
| `skipPathPatterns` | `**/*.md, doc/**, docs/**, **/*.txt` | When **all** changed files match, no job is dispatched and no comment is posted |
| `minSeverity` | `low` | Verdicts below it are counted, not listed |
| `maxReportBytes` | 10 MB (1–50 MB) | Upper bound per uploaded report |
| `commentWhenUnaffected` | `false` | Also comment when no verdict is affected, mitigated or needs review |
| `maxAiFindings` | `100` (1–500) | Candidates the AI assesses per run, highest severity first |
| `formalDecision` | `none` | `request-changes-on-affected` also makes the result a review decision; see [Formal decision](#formal-decision) |
| `decisionMinSeverity` | `high` | Lowest severity of an affected finding that requests changes |

The AI agent runs within the shared `agent.budget.*` limits (rounds, tokens per
call, history size); see [AGENT.md](AGENT.md#configuration-reference).

### Formal decision

With `formalDecision = request-changes-on-affected` the result comment is
submitted as a review with a decision, taken from the stored verdicts only:

| This commit | Earlier decision of the workflow on the PR | Review action |
|---|---|---|
| An `AFFECTED_BY_CHANGE` finding at or above `decisionMinSeverity` | any | **Request changes**, naming the blocking findings |
| None such | **Request changes** | **Approve**, only to lift that request |
| None such | none, or **Approve** | none: a plain comment as usual (or nothing, see `commentWhenUnaffected`) |

- Only `AFFECTED_BY_CHANGE` blocks. `NEEDS_HUMAN`, `MITIGATED_BY_CHANGE`,
  `NOT_AFFECTED` and candidates over the AI limit never request changes.
- The workflow approves **only** to lift its own pending change request. A
  plain "changes requested" would otherwise stay on GitHub and Gitea after the
  fix, because a comment review does not clear it. The approval says it only
  lifts the vulnerability check and is not a review of the pull request; if
  approvals of the bot account count towards your branch protection, keep that
  in mind or leave the mode at `none`.
- The posted action is stored per scan (`security_scans.formal_decision`), so
  the next run knows whether a request is pending. A review the provider
  refuses (for example a bot that may not review) falls back to a plain
  comment and is not recorded.
- Providers without review decisions (GitLab, Bitbucket, Azure DevOps) get the
  comment; their `postReviewAction` is a no-op.

## Upload endpoint

```text
POST /api/workflow-report/{runId}/{secret}[?basePath=/checkout/dir]
Content-Type: application/sarif+json | application/vnd.cyclonedx+json | application/json
X-AI-Bot-Signature: sha256=<hex>        (optional, HMAC-SHA256 of the body with the run's callback secret)
```

Accepted formats, detected from the root keys: SARIF 2.1.0 (Trivy, Grype,
osv-scanner, Snyk), CycloneDX 1.4–1.6 JSON with `vulnerabilities`, and
osv-scanner JSON.

| Code | When |
|---|---|
| 202 | New report stored: `{"scanId": …, "findings": n}` |
| 200 | Same report re-sent |
| 401 | Wrong secret or signature |
| 409 | Run is terminal, or a different report was already received for the run |
| 413 | Body over `maxReportBytes` |
| 400 | Unreadable report, or not a `cve-impact` run |

Once the report is stored the waiting run continues. CI failures reach the
run through the `status_url` callback or the CI-run poller; a timeout uses
the target's `timeout_seconds`. Each ends the run with one comment naming the
reason.

## Security notes

- **Trusted CI definition.** The dispatch ref defaults to the default branch,
  so a PR cannot alter the scan job or read the upload secret through a
  modified workflow file.
- **No build execution of PR code.** Use filesystem-mode scanners
  (`trivy fs`, `syft dir:`, `osv-scanner`). Scanners that run the build
  (e.g. `cdxgen` with Maven or Gradle resolution) execute PR code and are
  unsafe for untrusted PRs.
- **Fork PRs.** Providers that cannot dispatch for fork heads (everything but
  GitHub) skip with a comment.
- **Per-run secret** in the upload URL, compared in constant time, optional
  HMAC, and `409` once the run is terminal — the rules of the deployment
  callback. The secret never appears in logs, run steps or comments.
- **Untrusted reports.** Bodies are bounded before parsing, JSON nesting and
  string lengths are capped, at most 5 000 findings are imported (more makes
  the scan `PARTIAL`, which the comment says), malformed findings are skipped
  and counted, text is truncated, and only `http(s)` references are kept.
  Report text is escaped in the comment.
- **No model-made facts.** The AI can only set one of four verdicts on the
  candidates it was given; a reference over the limit, or an unknown one, is
  rejected. Versions, IDs and severities come from the stored scan rows, and
  positive verdicts need evidence the bot verified.
- **Untrusted text to the model.** Advisory titles, the PR title and the diff
  reach the agent only inside data fences (titles as JSON string values), and
  its prompt tells it to treat them as data. The reasoning it writes is
  escaped in the comment like report text.
- **Restart.** A run still waiting when the bot restarts is failed with a
  comment; `@bot cve-impact` runs it again with a new scan.

## Data model

| Table | Content |
|---|---|
| `security_scans` | One row per uploaded report = one scanned PR head commit: scope, PR, run, **branch** (the PR's head branch), commit and reported commit, tool, format, digest, `COMPLETE`/`PARTIAL`, counts, `received_at`, and the formal review action posted for it (`formal_decision`) |
| `vulnerabilities` | Catalogue, deduplicated across scans and aliases (CVE preferred as primary ID); highest reported severity and CVSS score |
| `vulnerability_occurrences` | One finding of one scan: package, purl, installed and fixed versions, manifest path, reported severity |
| `cve_impact_entries` | One verdict per candidate of an output (`O1234-V3`): the occurrence it is about, the verdict, who decided it (`AI`, `SYSTEM`), the reasoning and, for AI verdicts, the verified evidence (`evidence_json`); the PR comment is rendered from these rows |

The [Security page](USER_GUIDE.md#security) shows these rows as absolute figures
per commit, grouped by branch: a commit's figure is its latest scan (a later
scan of the same commit can find more, because the scanner's database grows),
and a timeline uses `received_at`.

The comment's references (`O1234`, `O1234-V1`) are the stored output and its
entries.
