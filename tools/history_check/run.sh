#!/bin/bash
# Checks for the check-history backup format (export, import, merge, CSV), saved cars and the power type.
# Needs JAVA_HOME (JDK 17+), the Android SDK (android-35, compile only) and the app built once.
here="$(cd "$(dirname "$0")" && pwd)"
app="$here/../../app/src/main/java/com/obdreader/app"
exec "$here/../kotlin_check.sh" HistoryCheckKt \
  "$app/HistoryBackup.kt" "$app/CheckHistory.kt" "$app/Cars.kt" "$app/PowerType.kt" "$app/Diagnostics.kt" "$app/Units.kt" "$app/ObdParser.kt" \
  "$app/Battery12V.kt" "$app/MainBattery.kt" "$app/Alerts.kt" \
  "$here/SessionStub.kt" "$here/CarsCheck.kt" "$here/PowerCheck.kt" "$here/HistoryCheck.kt"
