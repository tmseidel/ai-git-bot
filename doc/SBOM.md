# Software Bill of Materials (SBOM)

Every published Docker image (`tmseidel/ai-git-bot`) comes with an SBOM: a
list of everything inside it, which you can feed into vulnerability scanners
such as Dependency-Track, Grype or Docker Scout.

## What you get

| Where | Format | Contents |
|-------|--------|----------|
| Signed attestation on the image | CycloneDX | Everything: OS and toolchain packages + the bot's Java dependencies |
| Signed attestation on the image | SPDX | The same, for tools that only read SPDX (e.g. Docker Scout) |
| `/app/sbom.cdx.json` inside the image | CycloneDX | The bot's Java dependencies only |
| `/actuator/sbom/application` of the running bot (off by default) | CycloneDX | The bot's Java dependencies only |

What is covered:

- **Java dependencies** come straight from the Maven build: exact group IDs,
  artifact IDs, versions and the dependency tree.
- **OS and toolchain packages** (Ubuntu packages, Node.js, .NET, Go, Ruby,
  Python, …) come from scanning the image.
- Individual files are not listed, only packages.
- Many third-party packages carry no supplier information, because their own
  package metadata has none.

SBOM attestations exist for images published by the release workflow since
SBOM support was added; older images have none.

## Quick look with Docker Scout

Docker Scout picks up the attached SBOM automatically:

```bash
docker scout sbom --format list tmseidel/ai-git-bot:<version>
docker scout cves tmseidel/ai-git-bot:<version>
```

Add `--platform linux/arm64` to look at the arm64 image.

## Downloading the signed SBOM

To import the SBOM into another tool, download it with
[cosign](https://docs.sigstore.dev/cosign/system_config/installation/) (v2.2+).
This also checks that it was signed by this project's release workflow.
You also need `jq` and Docker.

Each platform (`amd64`, `arm64`) has its own SBOM. First look up the image of
your platform:

```bash
IMAGE=tmseidel/ai-git-bot
VERSION=1.35.0          # or latest
ARCH=amd64              # or arm64

DIGEST=$(docker buildx imagetools inspect "$IMAGE:$VERSION" --format '{{json .Manifest}}' \
  | jq -r --arg arch "$ARCH" '.manifests[] | select(.platform.os == "linux" and .platform.architecture == $arch) | .digest')
```

Then verify and save the CycloneDX SBOM:

```bash
cosign verify-attestation --type cyclonedx \
  --certificate-identity 'https://github.com/tmseidel/ai-git-bot/.github/workflows/docker-publish.yml@refs/heads/main' \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com \
  "$IMAGE@$DIGEST" \
  | head -n 1 \
  | jq -r '.payload' | base64 -d | jq '.predicate' > ai-git-bot.cdx.json
```

If the signature does not check out, cosign prints an error and nothing is
saved. For SPDX, use `--type spdxjson` and save to e.g. `ai-git-bot.spdx.json`.

You can then upload `ai-git-bot.cdx.json` to Dependency-Track, or scan it with
`grype sbom:ai-git-bot.cdx.json`.

## Serving the SBOM from the running bot

The bot can serve the SBOM of its Java dependencies (not the OS packages) over
HTTP. This is off by default. To turn it on, set:

```yaml
environment:
  MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE: health,info,prometheus,sbom
```

The variable *replaces* the default list (`health,info,prometheus`), so keep
those entries when adding `sbom`.

- `GET /actuator/sbom` lists the available SBOMs: `{"ids":["application"]}`
- `GET /actuator/sbom/application` returns the CycloneDX document

> **Warning:** all `/actuator/**` endpoints are reachable **without
> authentication**. Once enabled, anyone who can reach the bot can read its
> exact dependency versions. Only enable the endpoint if the bot is not
> publicly reachable, or restrict `/actuator/sbom` at your reverse proxy.
