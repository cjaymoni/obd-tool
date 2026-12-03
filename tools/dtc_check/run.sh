#!/bin/bash
# Checks for fault-code descriptions. Needs JAVA_HOME (JDK 17+) and the app built once.
here="$(cd "$(dirname "$0")" && pwd)"
app="$here/../../app/src/main/java/com/obdreader/app"
exec "$here/../kotlin_check.sh" DtcCheckKt "$app/DtcDescriptions.kt" "$here/DtcCheck.kt"
