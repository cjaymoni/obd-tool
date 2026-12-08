#!/bin/bash
# Checks for fault-code descriptions (with the maker code lists in maker-codes/) and for reading codes from every
# computer. Needs JAVA_HOME (JDK 17+) and the app built once.
here="$(cd "$(dirname "$0")" && pwd)"
app="$here/../../app/src/main/java/com/obdreader/app"
export MAKER_CODES_DIR="$here/../../maker-codes"
exec "$here/../kotlin_check.sh" DtcCheckKt "$app/DtcDescriptions.kt" "$app/MakerCodeList.kt" "$app/MakerCodeData.kt" \
  "$app/ObdParser.kt" "$app/PidTable.kt" "$app/DemoLink.kt" "$app/AdapterChip.kt" \
  "$app/AllComputers.kt" "$app/Diagnostics.kt" "$app/MakerProbe.kt" "$app/Units.kt" \
  "$here/../history_check/SessionStub.kt" "$here/AllComputersCheck.kt" "$here/MakerListCheck.kt" "$here/DtcCheck.kt"
