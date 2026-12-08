#!/bin/bash
# Checks for display units. Needs JAVA_HOME (JDK 17+) and the app built once.
here="$(cd "$(dirname "$0")" && pwd)"
app="$here/../../app/src/main/java/com/obdreader/app"
exec "$here/../kotlin_check.sh" UnitsCheckKt "$app/Units.kt" "$app/PidTable.kt" "$app/DemoLink.kt" "$app/AdapterChip.kt" "$app/ObdParser.kt" "$app/Diagnostics.kt" "$here/../history_check/SessionStub.kt" "$here/UnitsCheck.kt"
