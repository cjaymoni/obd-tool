#!/bin/bash
# Checks for fault-code descriptions (with the maker code lists in maker-codes/) and for reading codes from every
# computer. Needs JAVA_HOME (JDK 17+) and the app built once.
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
app="$root/app/src/main/java/com/obdreader/app"
export MAKER_CODES_DIR="$root/maker-codes"
# the repo root on the run classpath, so the app's resource lookup (/maker-codes/<maker>.csv) finds the CSVs
export KOTLIN_CHECK_RUN_CP="$root"
# the CSVs' last commit, to check the app's date read for the lists isn't older (empty outside git)
MAKER_CODES_COMMIT_DATE="$(git -C "$root" log -1 --format=%cs -- 'maker-codes/*.csv' 2>/dev/null || true)"
export MAKER_CODES_COMMIT_DATE
exec "$here/../kotlin_check.sh" DtcCheckKt "$app/DtcDescriptions.kt" "$app/MakerCodeList.kt" \
  "$app/ObdParser.kt" "$app/PidTable.kt" "$app/DemoLink.kt" "$app/AdapterChip.kt" \
  "$app/AllComputers.kt" "$app/Diagnostics.kt" "$app/MakerProbe.kt" "$app/Units.kt" \
  "$here/../history_check/SessionStub.kt" "$here/AllComputersCheck.kt" "$here/MakerListCheck.kt" "$here/DtcCheck.kt"
