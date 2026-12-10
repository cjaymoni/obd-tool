#!/bin/bash
# Checks the plain titles for fault codes (maker-codes/plain-titles.tsv, read by PlainTitles.kt): every description
# the app can give a known code has one. Needs JAVA_HOME (JDK 17+) and the app built once.
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
app="$root/app/src/main/java/com/obdreader/app"
export MAKER_CODES_DIR="$root/maker-codes"
# the repo root on the run classpath, so the app's resource lookups (/maker-codes/…) find the files
export KOTLIN_CHECK_RUN_CP="$root"
exec "$here/../kotlin_check.sh" PlainCheckKt "$app/PlainTitles.kt" "$app/DtcDescriptions.kt" "$app/MakerCodeList.kt" "$here/PlainCheck.kt"
