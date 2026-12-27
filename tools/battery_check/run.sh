#!/bin/bash
# Checks for the 12V battery checks, the main-battery estimate, the battery log and how battery results are saved.
# Needs JAVA_HOME (JDK 17+), the Android SDK (android-35, compile only) and the app built once.
here="$(cd "$(dirname "$0")" && pwd)"
app="$here/../../app/src/main/java/com/obdreader/app"
exec "$here/../kotlin_check.sh" BatteryCheckKt \
  "$app/Battery12V.kt" "$app/Battery12VRunner.kt" "$app/MainBattery.kt" "$app/BatteryLog.kt" "$app/Alerts.kt" "$app/PowerType.kt" \
  "$app/DemoLink.kt" "$app/AdapterChip.kt" "$app/ObdParser.kt" "$app/PidTable.kt" "$app/HistoryBackup.kt" "$app/CheckHistory.kt" \
  "$app/Cars.kt" "$app/Diagnostics.kt" "$app/Units.kt" "$here/../history_check/SessionStub.kt" "$here/BatteryCheck.kt"
