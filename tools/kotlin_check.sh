#!/bin/bash
# Compile some app sources with a check file and run it on the computer, using the Kotlin compiler
# Gradle already downloaded (no project dependency). Needs a JDK 17+ in JAVA_HOME and the app built once.
#   tools/kotlin_check.sh <MainClass> <source.kt>...
# Sources may use org.json (desktop jar from the Gradle cache) and, to compile only, android.* types.
# KOTLIN_CHECK_RUN_CP, if set, is added to the classpath the check runs with (for resources, e.g. the repo root).
set -euo pipefail
main="$1"; shift
C="$HOME/.gradle/caches/modules-2/files-2.1"
V=2.0.21
# newest matching jar, never a -sources or -javadoc jar
jar() { ls $C/$1 2>/dev/null | grep -vE -- '-(sources|javadoc)\.jar$' | sort | tail -1; }
STD=$(jar "org.jetbrains.kotlin/kotlin-stdlib/$V/*/kotlin-stdlib-$V.jar")
[ -n "$STD" ] || { echo "Kotlin $V not in the Gradle cache: build the app once first" >&2; exit 2; }
# the OLDEST org.json in the cache: like Android's, the old versions have no nesting-depth limit
JSON=$(ls $C/org.json/json/*/*/json-*.jar 2>/dev/null | grep -vE -- '-(sources|javadoc)\.jar$' | sort | head -1)
ANDROID_JAR=$(ls "${ANDROID_HOME:-$HOME/Library/Android/sdk}"/platforms/android-35/android.jar 2>/dev/null || true)
CP="$(jar "org.jetbrains.kotlin/kotlin-compiler-embeddable/$V/*/*.jar"):$STD"
CP="$CP:$(jar "org.jetbrains.kotlin/kotlin-script-runtime/$V/*/*.jar"):$(jar "org.jetbrains.kotlin/kotlin-reflect/$V/*/kotlin-reflect-$V.jar")"
CP="$CP:$(jar "org.jetbrains.kotlin/kotlin-daemon-embeddable/$V/*/*.jar"):$(jar "org.jetbrains.intellij.deps/trove4j/*/*/*.jar")"
CP="$CP:$(jar "org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/*/*/*.jar"):$(jar "org.jetbrains/annotations/13.0/*/annotations-13.0.jar")"
# the desktop org.json goes first: android.jar only has stubs of it
COMPILE_CP="$STD${JSON:+:$JSON}${ANDROID_JAR:+:$ANDROID_JAR}"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
if ! "${JAVA_HOME:?set JAVA_HOME to a JDK 17+}/bin/java" -cp "$CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -cp "$COMPILE_CP" -d "$out" "$@" > "$out/compile.log" 2>&1; then
  grep -v "unable to find kotlin-stdlib" "$out/compile.log" >&2
  echo "Compile failed" >&2
  exit 1
fi
"$JAVA_HOME/bin/java" -cp "$out:$STD${JSON:+:$JSON}${KOTLIN_CHECK_RUN_CP:+:$KOTLIN_CHECK_RUN_CP}" "$main"
