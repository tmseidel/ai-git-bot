# CVE Impact

> Workflow key: **`cve-impact`** · Opt-in per bot · Category `SECURITY`.

## The problem it solves

For every pull request, the workflow answers two questions:

1. **Does this PR fix a known vulnerability?**
2. **Does this PR make the software affected by a vulnerability?** It may add a
   vulnerable dependency or change a version into an affected range.

The bot does **not** scan. Your repository's own CI scans the PR's base and
head commits with the scanner you already use (Trivy, Grype, osv-scanner,
Snyk, …) and uploads both reports to the bot. Versions, vulnerability IDs and
severities always come from the scanner; the bot only compares the two scans,
stores the result as structured data and posts one comment.

## How it works

```text
PR opened / updated
   │
   ▼
cve-impact ──(1) dispatch──▶ CI job (cve-scan.yml, from the default branch)
   │ run = WAITING_DEPLOY      checks out base_sha and head_sha, scans both
   │◀──(2) POST report role=base ──┤
   │◀──(2) POST report role=head ──┘
   ▼
(3) import → security_scans / vulnerabilities / vulnerability_occurrences
(4) compare base ↔ head → cve_impact_entries → PR comment
```

While it waits for CI, the run does **not** hold the bot's AI concurrency
slot, so the bot's other workflows keep running. The comparison makes no AI
request.

### Outcome classes

| Class | Rule |
|---|---|
| `INTRODUCED_BY_DEPENDENCY` | Finding in head only (new package, or a version change into an affected range) |
| `STILL_AFFECTED` | Finding in both; the PR changed the version, but the new one is still vulnerable |
| `FIXED_BY_UPGRADE` | Finding in base only; the package is still at that location in head |
| `FIXED_BY_REMOVAL` | Finding in base only; the package is gone from that location in head |
| `UNCHANGED` | Finding in both with the same version (counted only) |

Findings are matched by `(vulnerability, package without version, manifest
path)`. A vulnerability matches across its aliases: the same finding reported
as `CVE-2021-23337` in base and as `GHSA-35jh-r3h4-6jhm` in head is
`UNCHANGED`. Scanners only list vulnerable packages, so for a finding that
disappeared the bot reads the manifest file at the head commit to tell an
upgrade from a removal.

## Setup

### 1. Create a `CI_ACTION_CVE_REPORT` deployment target

*System settings → Deployment targets → New*, strategy
`CI_ACTION_CVE_REPORT`, timeout `900` seconds, config:

```json
{
  "workflowRef": "cve-scan.yml",
  "pollIntervalSeconds": 15,
  "inputs": {
    "base_sha":   "{baseSha}",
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
- Placeholders: `{baseSha}`, `{baseRef}`, `{headSha}`, `{headRef}`,
  `{defaultBranch}`, `{reportUploadUrl}`, plus the `CI_ACTION` ones
  (`{prNumber}`, `{sha}`, `{branch}`, `{repoOwner}`, `{repoName}`, `{runId}`,
  `{callbackUrl}`, `{callbackSecret}`). Unknown placeholders and a config
  that never passes `{reportUploadUrl}` are rejected on save.
- Providers: GitHub Actions, Gitea Actions ≥ 1.21, GitLab CI and Bitbucket
  Pipelines, as for [`CI_ACTION`](PR_WORKFLOWS_CI_ACTIONS.md). Azure DevOps
  cannot dispatch; there the workflow skips with a comment.

### 2. Add the scan job to the default branch

Example for GitHub / Gitea Actions with Trivy (`.github/workflows/cve-scan.yml`
or `.gitea/workflows/cve-scan.yml`). The job scans both commits and **uploads
each report back to the bot** at `report_url`, one `POST` per role. Without
both uploads the run waits until the target's timeout.

The job needs only `git`, `curl` and Trivy; neither the bot nor Trivy needs a
JDK or a build tool. Projects with a `pom.xml` need one addition, see
[Maven projects](#maven-projects).

```yaml
name: cve-scan
on:
  workflow_dispatch:
    inputs:
      base_sha:   { required: true }
      head_sha:   { required: true }
      head_ref:   { required: false }
      pr_number:  { required: false }
      report_url: { required: true }   # https://<bot>/api/workflow-report/<runId>/<secret>
      status_url: { required: true }   # https://<bot>/api/workflow-callback/<runId>/<secret>

jobs:
  scan:
    runs-on: ubuntu-latest
    steps:
      # Both URLs carry the run secret: keep them out of the log.
      - name: Mask bot URLs
        run: |
          echo "::add-mask::${{ inputs.report_url }}"
          echo "::add-mask::${{ inputs.status_url }}"

      - uses: actions/checkout@v4
        with: { fetch-depth: 0 }

      - name: Install Trivy
        run: curl -sfL https://raw.githubusercontent.com/aquasecurity/trivy/main/contrib/install.sh | sh -s -- -b /usr/local/bin v0.77.0

      - name: Check out base and head
        run: |
          # The head commit of a fork PR is not on a branch of this repository: fetch it by SHA.
          git fetch --no-tags origin "${{ inputs.head_sha }}" "${{ inputs.base_sha }}"
          git worktree add /tmp/base "${{ inputs.base_sha }}"
          git worktree add /tmp/head "${{ inputs.head_sha }}"

      # Trivy downloads its ~140 MB vulnerability DB on every fresh runner; keep it between runs.
      - uses: actions/cache@v4
        with:
          path: ~/.cache/trivy
          key: cve-scan-trivy-${{ inputs.base_sha }}
          restore-keys: cve-scan-trivy-

      # Filesystem mode only: the PR's build is never executed.
      - name: Scan base
        run: trivy fs --scanners vuln --format sarif --output /tmp/base.sarif /tmp/base
      - name: Scan head
        run: trivy fs --scanners vuln --format sarif --output /tmp/head.sarif /tmp/head

      # Send both reports back to the bot. The run continues once both are stored.
      - name: Upload base report to the bot
        run: |
          curl -fsS -X POST "${{ inputs.report_url }}?role=base&basePath=/tmp/base" \
               -H "Content-Type: application/sarif+json" \
               --data-binary @/tmp/base.sarif
      - name: Upload head report to the bot
        run: |
          curl -fsS -X POST "${{ inputs.report_url }}?role=head&basePath=/tmp/head" \
               -H "Content-Type: application/sarif+json" \
               --data-binary @/tmp/head.sarif

      # Any failed step ends the bot's run at once with this message instead of a timeout.
      - name: Report failure to the bot
        if: failure()
        run: |
          curl -fsS -X POST "${{ inputs.status_url }}" \
               -H "Content-Type: application/json" \
               -d '{"status":"FAILED","errorMessage":"cve-scan job failed"}'
```

The bot answers each upload with:

- `202` and `{"scanId": …, "findings": n}`: the report is stored.
- `200`: the same report was already stored, for example by a retried step.
  Repeating an upload is safe.
- `4xx`: the upload was rejected (see [Upload endpoint](#upload-endpoint)).
  `curl -f` then fails the step, and the failure step tells the bot.

No success callback is needed: the second upload wakes the run.

To sign the uploads, pass the secret as an extra input
`"callback_secret": "{callbackSecret}"` (mask it like the URLs) and add the
HMAC-SHA256 of the body as a header:

```bash
sig=$(openssl dgst -sha256 -hmac "${{ inputs.callback_secret }}" -r /tmp/head.sarif | cut -d' ' -f1)
curl -fsS -X POST "${{ inputs.report_url }}?role=head&basePath=/tmp/head" \
     -H "Content-Type: application/sarif+json" \
     -H "X-AI-Bot-Signature: sha256=$sig" \
     --data-binary @/tmp/head.sarif
```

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

Projects without a `pom.xml` (npm, Go, Python, … lockfiles) are not affected.
For Maven projects, pick one of these.

#### Option 1: a Maven mirror (recommended)

If you run a repository proxy (Nexus, Artifactory, Reposilite, …), let Trivy
fetch the POMs from it instead of Maven Central. The job still needs nothing
but Trivy (0.73 or newer). Store the proxy URL as the repository or
organisation variable `MAVEN_MIRROR_URL` and replace the two scan steps:

```yaml
      # Written by the job, not read from the repository: the PR cannot redirect it.
      - name: Configure Trivy's Maven mirror
        run: |
          cat > /tmp/trivy.yaml <<EOF
          scan:
            maven:
              mirrors:
                - source: https://repo.maven.apache.org/maven2/
                  targets:
                    - ${{ vars.MAVEN_MIRROR_URL }}
          EOF
      - name: Scan base
        run: trivy fs --config /tmp/trivy.yaml --scanners vuln --format sarif --output /tmp/base.sarif /tmp/base
      - name: Scan head
        run: trivy fs --config /tmp/trivy.yaml --scanners vuln --format sarif --output /tmp/head.sarif /tmp/head
```

A proxy that needs credentials is better configured as a `<mirror>` with a
`<server>` entry in `~/.m2/settings.xml`, which Trivy reads as well; a
config-file mirror can only take credentials inside the URL.

#### Option 2: fill a cached `~/.m2` with Maven

Without a proxy, let Maven download the base commit's POMs once and keep them
in the cache; the head scan then downloads only what the PR adds. This is the
only setup that needs a JDK and Maven. Insert these steps before **Scan base**:

```yaml
      - uses: actions/cache@v4
        with:
          path: ~/.m2/repository
          key: cve-scan-m2-${{ inputs.base_sha }}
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
      # Base commit only: it is merged, trusted code. Multi-module projects: `install -DskipTests`.
      - name: Fill the Maven cache from the base commit
        continue-on-error: true
        run: mvn -B -q -f /tmp/base/pom.xml dependency:resolve
```

Never run Maven on the head commit: a PR can change `pom.xml` or
`.mvn/extensions.xml` so that Maven runs the PR's code with the job's
permissions.

Do not use `--offline-scan` instead. It stops all Maven requests, but Trivy
then skips every dependency whose version comes from a POM it cannot find;
for a Spring Boot project without a filled `~/.m2` that is most of them, and
the comparison would miss real vulnerabilities.

If the runner is already blocked, the next run fails with the same error
whatever you change; wait for the time given in `Retry-After`.

Pass `basePath` (the directory the scanner ran in) whenever the scanner writes
absolute paths (osv-scanner, Grype CycloneDX): the bot strips it so base and
head locations compare equal. Without it the bot strips the directory common
to all paths of the report.

### 3. Enable the workflow

Tick **CVE Impact** in the workflow configuration and select the target in
**CVE report target** — the dropdown lists only `CI_ACTION_CVE_REPORT`
targets. A bot can run `cve-impact` (its own target) next to `e2e-test` (the
bot's deployment target); each dispatches its own CI job.

| Parameter | Default | Meaning |
|---|---|---|
| `cveReportTarget` | — (required) | The `CI_ACTION_CVE_REPORT` target |
| `skipPathPatterns` | `**/*.md, doc/**, docs/**, **/*.txt` | When **all** changed files match, no job is dispatched and no comment is posted |
| `minSeverity` | `low` | Changes below it are counted, not listed |
| `maxReportBytes` | 10 MB (1–50 MB) | Upper bound per uploaded report |
| `commentWhenUnaffected` | `false` | Also comment when nothing changed |

`@bot cve-impact` re-runs the workflow. Scans already stored for the same base
and head commits are reused, so no CI job is dispatched again.

## Upload endpoint

```text
POST /api/workflow-report/{runId}/{secret}?role=base|head[&basePath=/tmp/head]
Content-Type: application/sarif+json | application/vnd.cyclonedx+json | application/json
X-AI-Bot-Signature: sha256=<hex>        (optional, HMAC-SHA256 of the body with the run's callback secret)
```

Accepted formats, detected from the root keys: SARIF 2.1.0 (Trivy, Grype,
osv-scanner, Snyk), CycloneDX 1.4–1.6 JSON with `vulnerabilities`, and
osv-scanner JSON.

| Code | When |
|---|---|
| 202 | New report stored: `{"scanId": …, "findings": n}` |
| 200 | Same role re-sent with the same content |
| 401 | Wrong secret or signature |
| 409 | Run is terminal, or the role was already received with different content |
| 413 | Body over `maxReportBytes` |
| 400 | Unknown role, unreadable report, or not a `cve-impact` run |

When both roles are stored the waiting run continues. CI failures reach the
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
- **Restart.** A run still waiting when the bot restarts is failed with a
  comment; `@bot cve-impact` resumes it with the reports that already arrived.

## Data model

| Table | Content |
|---|---|
| `security_scans` | One row per uploaded report: scope, PR, run, role, expected and reported commit, tool, format, digest, `COMPLETE`/`PARTIAL`, counts |
| `vulnerabilities` | Catalogue, deduplicated across scans and aliases (CVE preferred as primary ID); highest reported severity and CVSS score |
| `vulnerability_occurrences` | One finding of one scan: package, purl, installed and fixed versions, manifest path |
| `cve_impact_entries` | Classification per output (`O1234-V3`), with the base and head occurrence it compares; the PR comment is rendered from these rows |

The comment's references (`O1234`, `O1234-V1`) are the stored output and its
entries.
