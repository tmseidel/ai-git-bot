#!/usr/bin/env bash
# Builds the image SBOM and attaches it to the platform image as signed cosign
# attestations. Called per platform by .github/workflows/image-build.yml;
# user-facing docs (what users get, how to retrieve it): doc/SBOM.md.
#
# Pipeline:
#   1. syft scans the pushed image for OS/toolchain packages (deb, npm, NuGet,
#      Go, gems, pip, ...), with the java-archive cataloger off.
#   2. The application SBOM from cyclonedx-maven-plugin (built in the Dockerfile's
#      dependency layer, exported via its `app-sbom` stage) is merged in: exact
#      Maven coordinates, hashes, scopes and the dependency graph.
#   3. jq adds what syft leaves out for the NTIA minimum elements (image purl,
#      Ubuntu CPE, supplier) and makes the image the single dependency root.
#   4. syft converts the result to SPDX.
#   5. Both are attested (CycloneDX: full detail; SPDX: the only format Docker
#      Scout reads) and verified.
#
# Design decisions (all tested):
#   - Not BuildKit's --sbom: its scanner reads /app/sbom.cdx.json *and* scans
#     app.jar, listing every application dependency twice.
#   - Not syft's java-archive cataloger: it misreads the Spring Boot fat jar
#     (missing dependencies, invented Maven coordinates).
#   - Not syft's sbom-cataloger to pick up /app/sbom.cdx.json: its import drops
#     hashes, scopes and the application component itself.
#   - Per-file entries (~40k paths + hashes) are dropped: they are not linked to
#     packages and only bloat the SBOM.
#   - cosign legacy .att storage (see attest below): Docker Scout ignores
#     cosign 3's default bundle format. The flag is deprecated; cosign is pinned
#     in the workflow.
#
# Local end-to-end run: .github/scripts/image-sbom-local.sh
#
# Usage: image-sbom.sh <image>@<index-digest> <arch> <application.cdx.json> [<out-dir>]
#   <out-dir>: also write image.cdx.json, image.spdx.json (and cosign.pub when
#   signing with a key) there.
# Needs: syft, cosign, docker, jq.
# Signing: with COSIGN_KEY/COSIGN_PUB a key pair, nothing goes to Rekor; otherwise
# keyless via GitHub OIDC, verified against COSIGN_CERT_IDENTITY (the signing
# workflow's identity, see .github/workflows/image-build.yml).
set -euo pipefail

image_ref=$1 arch=$2 app_sbom=$3 out_dir=${4:-}
image=${image_ref%@*}
out=$(mktemp -d)
cyclonedx_cli=cyclonedx/cyclonedx-cli:0.33.1@sha256:252c2e26f468c25fea1e63ecde1bc3198ad6e9dbb57f5ed3236bddcb2281b3a7

# The pushed digest is an index (image + BuildKit provenance); scanners and
# Docker Scout look at the platform image.
digest=$(docker buildx imagetools inspect --raw "$image_ref" \
  | jq -er --arg arch "$arch" '.manifests[] | select(.platform.architecture == $arch) | .digest')
target="$image@$digest"
echo "Platform image: $target"

# OS/toolchain packages. The java-archive cataloger misreads the Spring Boot
# fat jar; the Maven SBOM covers the Java dependencies instead. Per-file
# entries are dropped (packages stay complete).
SYFT_FILE_METADATA_SELECTION=none syft scan "registry:$target" \
  --select-catalogers '-java-archive-cataloger' -o "cyclonedx-json=$out/syft.cdx.json"

# Identifiers syft leaves out (NTIA): the image purl (Docker Hub images get the
# docker.io registry) and the NVD CPE of the OS (Ubuntu only; distros have no
# purl type). Set before the merge, which copies the image root into .components.
repository=$image
[[ ${image%%/*} == *[.:]* || ${image%%/*} == localhost ]] || repository=docker.io/$image
purl="pkg:oci/${image##*/}@${digest/:/%3A}?arch=$arch&repository_url=$repository"
jq --arg purl "$purl" '
  .metadata.component.purl = $purl
  | .components |= map(if .type == "operating-system" and .name == "ubuntu" and .cpe == null
      then .cpe = "cpe:2.3:o:canonical:ubuntu_linux:\(.version):*:*:*:\(if (.description // "") | test("LTS") then "lts" else "*" end):*:*:*"
      else . end)
' "$out/syft.cdx.json" > "$out/packages.cdx.json"

docker run --rm --user "$(id -u):$(id -g)" -v "$out:/sbom" -v "$(realpath "$app_sbom"):/app.cdx.json:ro" \
  "$cyclonedx_cli" merge --input-files /sbom/packages.cdx.json /app.cdx.json \
  --output-format json --output-file /sbom/merged.cdx.json

# Supplier = the pom's <organization> (cyclonedx-maven-plugin: publisher). The
# image becomes the single dependency root: it depends on every component
# nothing else depends on (incl. the application).
jq --slurpfile app "$app_sbom" '
  $app[0].metadata.component as $a
  | .metadata.component["bom-ref"] as $root
  | .metadata.supplier = {
      name: ($a.publisher // error("app SBOM has no publisher: set <organization> in pom.xml")),
      url: [$a.externalReferences[]? | select(.type == "website") | .url]}
  | .dependencies += [{ref: $root,
      dependsOn: ([.components[]["bom-ref"]] - [$root] - [.dependencies[].dependsOn[]?])}]
' "$out/merged.cdx.json" > "$out/image.cdx.json"

syft convert "$out/image.cdx.json" -o "spdx-json=$out/converted.spdx.json"
# syft convert ignores the image purl and derives its own; use ours.
jq --arg purl "$purl" '
  .packages |= map(if .SPDXID | startswith("SPDXRef-DocumentRoot-")
    then .externalRefs = [.externalRefs[]? | select(.referenceType != "purl")]
        + [{referenceCategory: "PACKAGE-MANAGER", referenceType: "purl", referenceLocator: $purl}]
    else . end)
' "$out/converted.spdx.json" > "$out/image.spdx.json"

# Checked before anything is signed: a broken SBOM must not be attested.
components=$(jq '.components | length' "$out/image.cdx.json")
maven=$(jq '[.components[] | select((.purl // "") | startswith("pkg:maven/"))] | length' "$out/image.cdx.json")
packages=$(jq '.packages | length' "$out/image.spdx.json")
spdx_maven=$(jq '[.packages[] | select(any(.externalRefs[]?;
  .referenceType == "purl" and (.referenceLocator | startswith("pkg:maven/"))))] | length' "$out/image.spdx.json")
echo "Image SBOM: CycloneDX $components components ($maven Maven), SPDX $packages packages ($spdx_maven Maven)"
(( maven > 0 )) || { echo "The image SBOM has no Maven components" >&2; exit 1; }
(( packages > 0 )) || { echo "The SPDX SBOM has no packages" >&2; exit 1; }
(( spdx_maven > 0 )) || { echo "The SPDX SBOM has no Maven packages" >&2; exit 1; }

if [[ -n "${COSIGN_KEY:-}" ]]; then
  sign=(--key "$COSIGN_KEY" --tlog-upload=false)
  verify=(--key "$COSIGN_PUB" --insecure-ignore-tlog)
else
  sign=()
  verify=(--certificate-identity "${COSIGN_CERT_IDENTITY:?keyless signing needs COSIGN_CERT_IDENTITY}"
          --certificate-oidc-issuer https://token.actions.githubusercontent.com)
fi

# Legacy .att storage: Docker Scout ignores cosign 3's default bundle format.
attest() {
  cosign attest --yes --new-bundle-format=false --use-signing-config=false "${sign[@]}" \
    --type "$1" --predicate "$2" "$target"
  cosign verify-attestation "${verify[@]}" --type "$1" "$target" > /dev/null
}
attest cyclonedx "$out/image.cdx.json"
attest spdxjson "$out/image.spdx.json"

if [[ -n "$out_dir" ]]; then
  mkdir -p "$out_dir"
  cp "$out/image.cdx.json" "$out/image.spdx.json" ${COSIGN_PUB:+"$COSIGN_PUB"} "$out_dir/"
fi
