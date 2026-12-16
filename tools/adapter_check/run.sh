#!/bin/bash
# Checks for adapter connections. Needs JAVA_HOME (JDK 17+) and the app built once.
here="$(cd "$(dirname "$0")" && pwd)"
app="$here/../../app/src/main/java/com/obdreader/app"
exec "$here/../kotlin_check.sh" AdapterCheckKt "$app/WifiAdapter.kt" "$app/UsbAdapter.kt" "$app/BleUart.kt" "$app/WifiElm327Connection.kt" "$app/Elm327Link.kt" "$app/AdapterChip.kt" "$app/FormatGuard.kt" \
  "$app/AutoConnect.kt" "$app/ConnectFailure.kt" "$app/VinAutoRead.kt" "$app/ObdParser.kt" "$app/DemoLink.kt" "$app/ObdOnUds.kt" "$app/Diagnostics.kt" "$app/Units.kt" "$app/PidTable.kt" "$here/../history_check/SessionStub.kt" "$here/BleCheck.kt" "$here/ChipCheck.kt" "$here/AdapterCheck.kt"
