#!/bin/bash
# Checks for the manufacturer-specific data probe. Needs JAVA_HOME (JDK 17+) and the app built once.
here="$(cd "$(dirname "$0")" && pwd)"
app="$here/../../app/src/main/java/com/obdreader/app"
exec "$here/../kotlin_check.sh" MakerCheckKt "$app/MakerProbe.kt" "$app/Diagnostics.kt" "$app/Units.kt" "$app/PidTable.kt" \
  "$app/ObdParser.kt" "$app/DemoLink.kt" "$app/AdapterChip.kt" "$here/../history_check/SessionStub.kt" "$here/MakerCheck.kt"
