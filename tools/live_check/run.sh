#!/bin/bash
# Checks for live-data polling order and timing. Needs JAVA_HOME (JDK 17+) and the app built once.
here="$(cd "$(dirname "$0")" && pwd)"
app="$here/../../app/src/main/java/com/obdreader/app"
exec "$here/../kotlin_check.sh" LiveCheckKt "$app/PollScheduler.kt" "$app/ScreenVisibility.kt" "$app/CodeCheck.kt" "$app/PidTable.kt" "$app/ObdParser.kt" "$app/DemoLink.kt" "$app/AdapterChip.kt" "$here/../history_check/SessionStub.kt" "$here/LiveCheck.kt"
