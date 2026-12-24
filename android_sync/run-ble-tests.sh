#!/bin/sh
# Pure JVM tests only; deliberately does not start Gradle or touch app build outputs.
set -eu
root=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
classes=$(mktemp -d "${TMPDIR:-/tmp}/kungur-ble-tests.XXXXXX")
trap 'rm -rf "$classes"' EXIT HUP INT TERM
java_bin=${JAVA_HOME:+$JAVA_HOME/bin/}
"${java_bin}javac" -encoding UTF-8 -d "$classes" \
  "$root/app/src/main/java/com/kungurai/sync/BleSessionIo.java" \
  "$root/app/src/main/java/com/kungurai/sync/BleProtocol.java" \
  "$root/app/src/test/java/com/kungurai/sync/BleRobustnessTest.java"
"${java_bin}java" -cp "$classes" com.kungurai.sync.BleRobustnessTest
