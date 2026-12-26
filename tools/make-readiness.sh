#!/usr/bin/env bash
# Emit the Gradle gate readiness receipt for the senioren-launcher fork.
# Pins every build-configuration input and every main-source Kotlin file.
set -euo pipefail

PROJECT="the project"
OUT="${1:-the project/tools/readiness.json}"

cd "$PROJECT"

# The stage being submitted. Each stage keeps its own file under tools/stages so a new stage
# never overwrites the text of the one before it: line 1 is the scope id, line 2 the requirement
# ids, and line 3 the reconciliation sentence the gate records.
#   STAGE=<id> bash tools/make-readiness.sh
STAGE_ID="${STAGE:-}"
if [ -z "$STAGE_ID" ]; then
  echo "set STAGE=<id>; available:" >&2
  ls tools/stages | sed 's/\.txt$//' | sed 's/^/  /' >&2
  exit 1
fi
STAGE_FILE="tools/stages/$STAGE_ID.txt"
[ -f "$STAGE_FILE" ] || { echo "no such stage: $STAGE_FILE" >&2; exit 1; }
SCOPE_ID=$(sed -n '1p' "$STAGE_FILE")
REQ_JSON=$(sed -n '2p' "$STAGE_FILE" | sed 's/[^,]*/"&"/g')
RECONCILIATION=$(sed -n '3p' "$STAGE_FILE")
case "$RECONCILIATION" in
  *'"'*|*'\'*) echo "reconciliation must not contain quotes or backslashes" >&2; exit 1;;
esac

mapfile -t FILES < <(
  {
    printf '%s\n' \
      settings.gradle.kts \
      build.gradle.kts \
      gradle.properties \
      gradle/libs.versions.toml \
      gradle/wrapper/gradle-wrapper.properties \
      app/build.gradle.kts \
      app/proguard-rules.pro \
      app/src/main/AndroidManifest.xml
    find app/src/main -name '*.kt' -type f
    find app/src/test -name '*.kt' -type f
    find app/src/main/res -name 'strings*.xml' -type f
  } | sed 's|\\|/|g' | sort -u
)

pins=""
for f in "${FILES[@]}"; do
  [ -f "$f" ] || { echo "missing pinned file: $f" >&2; exit 1; }
  h=$(sha256sum "$f" | cut -d' ' -f1)
  [ -n "$pins" ] && pins="$pins,"
  pins="$pins{\"path\":\"$f\",\"sha256\":\"$h\"}"
done

{
printf '{\n'
printf '  "schema": 1,\n'
printf '  "project": "%s",\n' "$PROJECT"
printf '  "scope_id": "%s",\n' "$SCOPE_ID"
printf '  "stage_id": "%s",\n' "$STAGE_ID"
printf '  "stages": [{"id":"%s","requirements":[%s],"source_complete":true}],\n' "$STAGE_ID" "$REQ_JSON"
printf '  "source_ready": true,\n'
# Optional renewal of a closed receipt for the same stage: RENEW_CLOSED_TICKET=<32-digit id>
if [ -n "${RENEW_CLOSED_TICKET:-}" ]; then
  printf '  "renew_closed_ticket": "%s",\n' "$RENEW_CLOSED_TICKET"
fi
printf '  "known_gaps": [],\n'
printf '  "source_pins": [%s],\n' "$pins"
# A stage that changes something covered by unit tests declares them as a second target:
#   TESTS=1 STAGE=<id> bash tools/make-readiness.sh
if [ -n "${MIGRATION:-}" ]; then
  # The debuggable release-signed bridge used once to carry data over from the debug package.
  printf '  "checks": [{"id":"release-apk","tool":"gradle","command":[":app:assembleRelease","-PmigrationDebuggable"],"cwd":"%s","environment":{}}],
' "$PROJECT"
elif [ -n "${RELEASE:-}" ]; then
  # A release build: the signed APK (assembleRelease runs lintVitalRelease and, in the launcher, R8).
  printf '  "checks": [{"id":"release-apk","tool":"gradle","command":[":app:assembleRelease"],"cwd":"%s","environment":{}}],\n' "$PROJECT"
elif [ -n "${TESTS:-}" ]; then
  printf '  "checks": [{"id":"debug-apk","tool":"gradle","command":[":app:assembleDebug"],"cwd":"%s","environment":{}},{"id":"unit-tests","tool":"gradle","command":[":app:testDebugUnitTest"],"cwd":"%s","environment":{}}],\n' "$PROJECT" "$PROJECT"
else
  printf '  "checks": [{"id":"debug-apk","tool":"gradle","command":[":app:assembleDebug"],"cwd":"%s","environment":{}}],\n' "$PROJECT"
fi
printf '  "reconciliation": "%s"\n' "$RECONCILIATION"
printf '}\n'
} > "$OUT"

echo "wrote $OUT (${#FILES[@]} pinned files)"
