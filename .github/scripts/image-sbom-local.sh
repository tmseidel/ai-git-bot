#!/usr/bin/env bash
# Runs the CI image-SBOM pipeline (image-sbom.sh) locally, end to end:
#   build image -> push to a throwaway local registry (as an index, like CI)
#   -> export app SBOM -> scan/merge/convert -> attest + verify (throwaway key)
#   -> extract the SBOMs again the way doc/SBOM.md describes.
#
# Usage: .github/scripts/image-sbom-local.sh        (from the repository root)
# Needs: docker with buildx, jq. syft and cosign are used from PATH if
# installed, otherwise run as containers. Nothing is pushed outside localhost.
# Results: target/image-sbom/ (image.cdx.json, image.spdx.json, cosign.pub)
set -euo pipefail

port=${SBOM_REGISTRY_PORT:-5000}
image=localhost:$port/ai-git-bot
out=$PWD/target/image-sbom
work=$(mktemp -d)
registry="image-sbom-local-registry"
arch=$(docker version --format '{{.Server.Arch}}')

cleanup() { docker rm -f "$registry" > /dev/null 2>&1 || true; rm -rf "$work"; }
trap cleanup EXIT
mkdir -p "$out" "$work/bin"

# Same versions as the workflow; containers only if the tool is not installed.
shim() {  # shim <name> <image>
  command -v "$1" > /dev/null && return
  cat > "$work/bin/$1" <<EOF
#!/usr/bin/env bash
exec docker run --rm -i --network host --user "\$(id -u):\$(id -g)" -e HOME="$work" \\
  -e TMPDIR="$work" -e COSIGN_PASSWORD -e SYFT_FILE_METADATA_SELECTION \\
  -e SYFT_REGISTRY_INSECURE_USE_HTTP -v "$work:$work" -v "$out:$out" -w "$work" $2 "\$@"
EOF
  chmod +x "$work/bin/$1"
}
shim syft anchore/syft:v1.57.2
shim cosign ghcr.io/sigstore/cosign/cosign:v3.1.6
export PATH=$work/bin:$PATH TMPDIR=$work SYFT_REGISTRY_INSECURE_USE_HTTP=true COSIGN_PASSWORD=

echo "==> Local registry on localhost:$port"
docker run -d --name "$registry" -p "$port:5000" registry:2 > /dev/null

echo "==> Building image and application SBOM (linux/$arch)"
docker buildx build --builder default -t "$image:local" .
docker buildx build --builder default --target app-sbom --output "type=local,dest=$work/app-sbom" .
docker push -q "$image:local"
# CI pushes an index (image + provenance); wrap the image the same way.
docker buildx imagetools create -t "$image:index" "$image:local"
index_digest=$(docker buildx imagetools inspect "$image:index" --format '{{.Manifest.Digest}}')

echo "==> Generating and attesting the image SBOM"
(cd "$work" && cosign generate-key-pair > /dev/null)
cp "$work/cosign.pub" "$out/"
COSIGN_KEY=$work/cosign.key COSIGN_PUB=$work/cosign.pub \
  .github/scripts/image-sbom.sh "$image@$index_digest" "$arch" "$work/app-sbom/application.cdx.json"

echo "==> Consumer side (doc/SBOM.md): resolve platform digest, verify, extract"
digest=$(docker buildx imagetools inspect "$image:index" --format '{{json .Manifest}}' \
  | jq -r --arg arch "$arch" '.manifests[] | select(.platform.os == "linux" and .platform.architecture == $arch) | .digest')
for type in cyclonedx:image.cdx.json spdxjson:image.spdx.json; do
  cosign verify-attestation --key "$work/cosign.pub" --insecure-ignore-tlog --type "${type%%:*}" "$image@$digest" 2> /dev/null \
    | head -n 1 | jq -r '.payload' | base64 -d | jq '.predicate' > "$out/${type#*:}"
done
jq -r '"CycloneDX: \(.components | length) components, \([.components[] | select((.purl // "") | startswith("pkg:maven"))] | length) Maven"' "$out/image.cdx.json"
jq -r '"SPDX:      \(.packages | length) packages"' "$out/image.spdx.json"

if docker scout version > /dev/null 2>&1; then
  echo "==> Docker Scout"
  # Same Maven count as above = Scout used our attestation; more (duplicates
  # with wrong coordinates) = Scout indexed the image itself.
  docker scout sbom --format json "registry://$image@$digest" 2> /dev/null \
    | jq -r '"Scout SBOM: \(.artifacts | length) packages, \([.artifacts[] | select(.type == "maven")] | length) Maven"'
fi
echo "==> Done. Results in $out (registry is removed on exit)"
