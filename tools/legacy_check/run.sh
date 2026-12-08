#!/bin/bash
# Checks for cars on the older (non-CAN) protocols and the demo car's non-CAN modes.
# Needs JAVA_HOME (JDK 17+) and the app built once.
here="$(cd "$(dirname "$0")" && pwd)"
app="$here/../../app/src/main/java/com/obdreader/app"
exec "$here/../kotlin_check.sh" LegacyCheckKt "$app/ObdParser.kt" "$app/Diagnostics.kt" "$app/Units.kt" "$app/PidTable.kt" "$app/DemoLink.kt" "$app/CodeCheck.kt" "$app/VinAutoRead.kt" "$app/LegacyInfo.kt" "$app/AdapterChip.kt" "$here/../history_check/SessionStub.kt" "$here/LegacyCheck.kt"
