#!/bin/bash
# Compile Alerts.kt with AlertsCheck.kt and run the checks. Uses the Kotlin compiler Gradle already
# downloaded (no project dependency). Needs a JDK 17+ in JAVA_HOME.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
repo="$here/../.."
C="$HOME/.gradle/caches/modules-2/files-2.1"
V=2.0.21
jar() { ls "$C"/$1 2>/dev/null | head -1; }
STD=$(jar "org.jetbrains.kotlin/kotlin-stdlib/$V/*/kotlin-stdlib-$V.jar")
CP="$(jar "org.jetbrains.kotlin/kotlin-compiler-embeddable/$V/*/*.jar"):$STD"
CP="$CP:$(jar "org.jetbrains.kotlin/kotlin-script-runtime/$V/*/*.jar"):$(jar "org.jetbrains.kotlin/kotlin-reflect/$V/*/kotlin-reflect-$V.jar")"
CP="$CP:$(jar "org.jetbrains.kotlin/kotlin-daemon-embeddable/$V/*/*.jar"):$(jar "org.jetbrains.intellij.deps/trove4j/*/*/*.jar")"
CP="$CP:$(jar "org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/*/*/*.jar"):$(jar "org.jetbrains/annotations/13.0/*/annotations-13.0.jar")"
[ -n "$STD" ] || { echo "Kotlin $V not in the Gradle cache: build the app once first" >&2; exit 2; }
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
"${JAVA_HOME:?set JAVA_HOME to a JDK 17+}/bin/java" -cp "$CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -cp "$STD" -d "$out" \
  "$repo/app/src/main/java/com/obdreader/app/Alerts.kt" "$here/AlertsCheck.kt" 2>&1 | grep -v "unable to find kotlin-stdlib" || true
"$JAVA_HOME/bin/java" -cp "$out:$STD" AlertsCheckKt
