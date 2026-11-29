# Security alert triage: AI exploitability analysis for scanner findings (concept)

## Goal

Turn the output of existing vulnerability scanners into **decisions**: for every reported vulnerability, AI-Git-Bot determines whether it is actually exploitable in *this* repository, shows the evidence, and proposes the next step: a fix PR, an issue, or a VEX statement that silences a proven false alarm.

The bot does **not** scan. Matching dependency versions against advisories is deterministic, well solved by Trivy, Grype, osv-scanner, Dependabot and CodeQL, and easy to run in GitHub, Gitea, GitLab or Bitbucket pipelines. The bot starts where those tools stop: judging relevance, which needs code understanding.

## Why this needs AI (and not another pipeline step)

Scanners report everything that *could* apply. Teams drown in findings, and most of them are not exploitable in their context. Deciding that requires answering, per finding:

- Does our code call the vulnerable function or use the affected feature at all?
- Can attacker-controlled input reach it?
- Is it on a production path, or only in tests, build tooling or dev dependencies?
- Does configuration or deployment already prevent it (feature disabled, hardened factory, network boundary)?

These questions require reading and reasoning over the codebase, the same capability `agentic-review` already uses. A CI step cannot answer them.

## Approach: report-based, enriched by one advisory source

| Layer | Owner | Output |
|---|---|---|
| 1. Inventory | CI (Syft, cdxgen, Trivy) | SBOM (CycloneDX / SPDX) |
| 2. Matching | CI (Trivy, Grype, osv-scanner, CodeQL, Dependabot) | Findings: SARIF 2.1.0, osv-scanner JSON, or CycloneDX with `vulnerabilities` |
| 3. Advisory details | Bot, deterministic | Affected functions/symbols, affected and fixed versions, references, from **OSV.dev** |
| 4. Exploitability analysis | **Bot, AI** | Verdict per finding with code evidence |
| 5. Action | Bot, human-approved | Comment, issue, fix PR, VEX proposal |

**Why a report and not direct queries against vulnerability databases:** version-range matching across ecosystems is a scanner's job, and re-implementing it would duplicate mature tools and let a model near facts that must be exact. A report is also the only input that works the same way on all five supported Git platforms: Gitea and Bitbucket have no native security-alert API.

**Why OSV.dev for enrichment:** it aggregates GitHub Security Advisories, PyPA, Go, RustSec and other databases behind one API. For several ecosystems it lists the affected functions, which is exactly what the reachability analysis needs. Its full dataset is downloadable, so air-gapped installations can point the bot at a local mirror.

**Role of the SBOM:** context, not the trigger. It tells the bot how a vulnerable package entered the build (for example *via `spring-boot-starter-web` 3.2*) and whether it is a runtime, test or dev dependency. Both feed the verdict and the fix suggestion.

## Triggers and entry points

| Trigger | Workflow | Scope |
|---|---|---|
| PR opened / new commits | PR workflow `security-triage` | Only findings the PR **introduces** (diff of the PR report against the base branch report). Cheap and immediately actionable. |
| Issue assigned to the bot, with a report attached or linked | Issue workflow `issue-security-triage` | Full triage of the default branch. A scheduled CI job on `main` produces the report and opens or updates a "Security scan" issue assigned to the bot, so **no new scheduler is needed** in AI-Git-Bot. |
| `@bot security recheck <ref>` | Both | Re-analyse one finding, for example after new information or a code change. |

## Outputs

1. **Comment** (PR) or **triage issue** (default branch) with one row per finding:
   stable reference (`S1234-V3`), vulnerability ID and aliases, package, installed and fixed version (from data), **verdict**, short reasoning, and evidence (`file:line` of the call site or of the mitigation).
2. **Verdicts:** `affected`, `not_affected`, `needs_human`. `not_affected` carries a VEX justification code (`vulnerable_code_not_present`, `vulnerable_code_not_in_execute_path`, `vulnerable_code_cannot_be_controlled_by_adversary`, `inline_mitigations_already_exist`, `component_not_present`).
3. **Fix PR** for `affected` findings: upgrade to the fixed version from the advisory data, adapting code where the upgrade breaks it (coding-agent workspace and validation).
4. **VEX proposal:** an OpenVEX document under `.vex/` (path configurable), delivered **as a PR**. Once merged, scanners that read VEX (`trivy --vex`, `grype --vex`) stop reporting the proven false alarm.
5. **Feedback hook:** verdicts use the structured-output and reference model from #566/#567, so reviewers can confirm or reject them with `@bot feedback S1234-V3 …` and confirmed reasoning can become repository lessons.

## Delivery shape

| Release | Contents | Usable result |
|---|---|---|
| S0 | Steps 1–5 | PR-scoped triage as a comment. Useful on its own. |
| S1 | Step 6 | Default-branch triage through the issue workflow, with a triage issue. |
| S2 | Step 7 | Fix PRs for `affected` findings. |
| S3 | Step 8 | VEX proposals as PRs. |
| S4 | Step 9 | Feedback and lessons on security verdicts (depends on #566 releases A/B). |

Optional extensions (steps 10–11) are not required for the Git-UI-only setup.

## Invariants that hold at every step

- **The bot does not scan.** No version-range matching or vulnerability database of its own; findings come only from the supplied report.
- **No model text becomes a fact.** Package versions, fixed versions, severity and vulnerability IDs come from the report and the advisory data. The model submits a verdict, justification and evidence through dedicated tools and cannot change those fields.
- **No automatic dismissal.** A `not_affected` verdict reaches the repository only through a human-merged VEX PR. A verdict without code evidence is downgraded to `needs_human`.
- **Report and advisory content is untrusted input.** Advisory descriptions, report fields and package metadata are passed to the model as data and never as instructions (prompt-injection resistance).
- **Only package identifiers leave the network.** Advisory lookups send package name, ecosystem and version, never source code. The OSV base URL is configurable (mirror) and lookups can be disabled entirely (offline mode, report data only).
- **Shared limits apply.** The workflow honours `agent.budget.*` (#607) and bounds findings per run; findings beyond the bound are listed as "not analysed", never silently dropped.
- **Existing workflows are untouched.** `review`, `agentic-review` and the issue workflows keep their behaviour when a bot also enables security triage.
- **Platform neutral first.** Every release works on GitHub, Gitea, GitLab, Bitbucket and Azure DevOps with a CI-produced report; provider-specific alert APIs are optional adapters.

## Steps

- [ ] **Step 1: Finding ingestion and normalisation.** Parsers for SARIF 2.1.0, osv-scanner JSON and CycloneDX 1.5+ `vulnerabilities`. Normalise into one finding record (vulnerability ID plus aliases, package PURL, installed version, manifest location, source tool, reported severity). Deduplicate by PURL and alias set (CVE ↔ GHSA). Persist per run with H2 and PostgreSQL migrations.
- [ ] **Step 2: Report acquisition.** Get the report from (a) the artifact of a CI run triggered or observed through the existing `CI_ACTION` strategy, (b) a configured path in the repository, or (c) an attachment or link on the triggering issue. For PRs, compute the delta against the base branch report.
- [ ] **Step 3: Advisory enrichment.** OSV client (`/v1/querybatch`, `/v1/vulns/{id}`) with a cache, configurable base URL and offline mode. Store affected ranges, fixed versions, affected symbols and references deterministically. Optional SBOM ingestion to resolve the dependency path and scope (runtime, test, dev).
- [ ] **Step 4: Agentic exploitability analysis.** Reuse the agentic-review loop and repository tools. Add submission tools for verdict, justification code, evidence locations and open questions. The prompt receives the normalised finding and the advisory data, not raw report text. Per-finding budget; batch related findings for the same package.
- [ ] **Step 5: Rendering (release S0).** Application-owned renderer for the PR comment, with stable references per run and finding. Severity counts computed by the server.
- [ ] **Step 6: Default-branch triage via issue workflow (release S1).** New `issue-security-triage` issue workflow; updates one triage issue per scan instead of posting duplicates; links to earlier verdicts for unchanged findings.
- [ ] **Step 7: Fix PRs (release S2).** For `affected` findings, hand over to the coding-agent workspace: bump to the fixed version from the data, adapt breaking code, run validation, open a PR that references the finding.
- [ ] **Step 8: VEX proposals (release S3).** Generate or update OpenVEX statements for confirmed `not_affected` verdicts; deliver as a PR; never overwrite human-authored statements.
- [ ] **Step 9: Feedback and lessons (release S4).** Register security verdicts as feedback targets (`S…-V…`) and allow repository-scoped lessons, for example *"XML parsing in this repository always goes through `SecureXmlFactory`."*
- [ ] **Step 10, optional: provider alert adapters.** Read GitHub code-scanning and Dependabot alerts (and GitLab vulnerability reports) directly, and write back dismissals only from merged VEX.
- [ ] **Step 11, optional: prioritisation signals.** EPSS score and CISA KEV membership as additional, deterministic ranking inputs.

## Not in scope

Running scanners or building an SBOM inside AI-Git-Bot; an own vulnerability database or matching logic; license compliance; secret scanning; container base-image rebuilds; runtime or dynamic testing (DAST); automatic dismissal of findings in any provider UI without a merged VEX.

## Open questions

1. How does `CI_ACTION` retrieve run artifacts per provider today, and what is missing for GitLab and Bitbucket? (to verify in the code)
2. One triage issue per scan, or one issue per `affected` finding plus a summary issue?
3. Which VEX format is the default: OpenVEX (simpler, separate file) or CycloneDX VEX (one document with the SBOM)?
4. Should PR triage block a formal approval when an `affected` finding with high severity is introduced, consistent with the formal decisions of `agentic-review`?

## Status

Proposal. Nothing is implemented. Depends on #567 (structured output) for steps 4–5 and on #568–#570 for step 9.
