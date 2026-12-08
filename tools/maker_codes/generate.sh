#!/bin/bash
# Regenerates app/src/main/java/com/obdreader/app/MakerCodeData.kt from maker-codes/*.csv (run after changing a CSV,
# then commit both). The sources' "read" date is the CSVs' last commit, or today while they have uncommitted changes.
# Needs JAVA_HOME (JDK 17+) and the app built once. Not named run.sh: it writes a file, it isn't a check.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
if [ -n "$(git -C "$root" status --porcelain -- 'maker-codes/*.csv')" ]; then
  read_date="$(date -u +%Y-%m-%d)"
else
  read_date="$(git -C "$root" log -1 --format=%cs -- 'maker-codes/*.csv')"
fi
MAKER_CODES_DIR="$root/maker-codes" OUT="$root/app/src/main/java/com/obdreader/app/MakerCodeData.kt" READ_DATE="$read_date" \
  "$here/../kotlin_check.sh" MakerCodesGenKt "$here/MakerCodesGen.kt"
