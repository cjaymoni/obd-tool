#!/bin/bash
# Checks for reading the VIN after connecting. Needs JAVA_HOME (JDK 17+) and the app built once.
here="$(cd "$(dirname "$0")" && pwd)"
app="$here/../../app/src/main/java/com/obdreader/app"
exec "$here/../kotlin_check.sh" VinCheckKt "$app/VinAutoRead.kt" "$app/ObdParser.kt" "$app/PidTable.kt" "$app/DemoLink.kt" "$app/AdapterChip.kt" "$here/../history_check/SessionStub.kt" "$here/VinCheck.kt"
