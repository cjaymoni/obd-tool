#!/bin/bash
# Checks for electric and hybrid cars (#70): the demo electric car's answers, the power type the app takes
# from them, and its driving alerts. Needs JAVA_HOME (JDK 17+) and the app built once.
here="$(cd "$(dirname "$0")" && pwd)"
app="$here/../../app/src/main/java/com/obdreader/app"
exec "$here/../kotlin_check.sh" EvCheckKt "$app/PowerType.kt" "$app/Alerts.kt" "$app/ObdParser.kt" "$app/PidTable.kt" \
  "$app/DemoLink.kt" "$app/AdapterChip.kt" "$app/CodeCheck.kt" "$here/../history_check/SessionStub.kt" "$here/EvCheck.kt"
