#!/bin/bash
# Checks for the fuel range rules (how far the fuel in the tank goes). Needs JAVA_HOME (JDK 17+),
# the Android SDK (android-35, compile only) and the app built once.
here="$(cd "$(dirname "$0")" && pwd)"
app="$here/../../app/src/main/java/com/obdreader/app"
exec "$here/../kotlin_check.sh" RangeCheckKt "$app/FuelRange.kt" "$app/Trip.kt" "$app/PidTable.kt" "$app/ObdParser.kt" "$app/DemoLink.kt" "$app/AdapterChip.kt" \
  "$here/../history_check/SessionStub.kt" "$here/RangeCheck.kt"
