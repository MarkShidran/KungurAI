#!/bin/sh
set -eu
root=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
out=$(mktemp -d "${TMPDIR:-/tmp}/kungur-upload-tests.XXXXXX")
trap 'rm -rf "$out"' EXIT HUP INT TERM
java_bin=${JAVA_HOME:+$JAVA_HOME/bin/}
"${java_bin}javac" -encoding UTF-8 -d "$out" \
    "$root/app/src/main/java/com/kungurai/sync/UploadPolicy.java" \
    "$root/app/src/main/java/com/kungurai/sync/LogRedactor.java" \
    "$root/host-tests/com/kungurai/sync/UploadPolicyHostTest.java"
"${java_bin}java" -cp "$out" com.kungurai.sync.UploadPolicyHostTest
