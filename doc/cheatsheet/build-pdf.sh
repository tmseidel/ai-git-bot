#!/usr/bin/env bash
# Renders the command cheat-sheet (ai-git-bot-cheatsheet.html) to an A4 PDF with WeasyPrint.
#
# Usage:
#   ./build-pdf.sh                 # -> ai-git-bot-cheatsheet-<version>.pdf next to this script
#   ./build-pdf.sh out/sheet.pdf   # custom output path
#
# The version comes from the project <version> in the root pom.xml; a -SNAPSHOT suffix is dropped,
# so on develop (e.g. 1.34.0-SNAPSHOT) the sheet is labelled with the upcoming release (1.34.0).
# The HTML carries placeholders that are filled in at render time (the HTML file itself is not
# changed):
#   @VERSION@  project version, e.g. 1.34.0
#   @DATE@     build date, e.g. 26 November 2026
# The generated PDF is git-ignored.
#
# Requirements: WeasyPrint >= 69 (e.g. `pipx install weasyprint`) and the "Ubuntu Sans" /
# "Ubuntu Sans Mono" fonts (DejaVu is used as fallback, which changes the layout).
set -euo pipefail

cd "$(dirname "$0")"

SRC="ai-git-bot-cheatsheet.html"
POM="../../pom.xml"

if ! command -v weasyprint >/dev/null 2>&1; then
  echo "weasyprint not found - install it, e.g. with: pipx install weasyprint" >&2
  exit 1
fi

# fc-list output is captured first: `fc-list | grep -q` trips pipefail via SIGPIPE.
FONTS="$(fc-list 2>/dev/null || true)"
if ! grep -qi "Ubuntu Sans" <<<"$FONTS"; then
  echo "warning: font 'Ubuntu Sans' not installed - falling back to DejaVu, layout may differ" >&2
fi

# Project version = first <version> outside the <parent> block (the parent one is Spring Boot's).
# tr strips the CRLF line endings of the pom.
VERSION="$(tr -d '\r' < "$POM" \
  | awk '/<parent>/ { p = 1 } /<\/parent>/ { p = 0; next }
         !p && match($0, /<version>[^<]+<\/version>/) {
           print substr($0, RSTART + 9, RLENGTH - 19); exit
         }')"
VERSION="${VERSION%-SNAPSHOT}"
if [ -z "$VERSION" ]; then
  echo "could not read the project version from $POM" >&2
  exit 1
fi

DATE="$(LC_ALL=C date '+%-d %B %Y')"
OUT="${1:-ai-git-bot-cheatsheet-${VERSION}.pdf}"

# Rendered from stdin, so --base-url is needed for the relative ../images/... references.
sed -e "s/@VERSION@/${VERSION}/g" -e "s/@DATE@/${DATE}/g" "$SRC" \
  | weasyprint --base-url "$PWD/" - "$OUT"

echo "wrote $OUT ($(weasyprint --version), cheat-sheet v${VERSION}, ${DATE})"
