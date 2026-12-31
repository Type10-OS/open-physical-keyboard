#!/bin/bash
# SPDX-License-Identifier: MIT
#
# Tests of the Java code that needs no Android: test/java.sh
# Compiler, JUnit and org.json come from an Android tree: the one this repository lies in, or
# ANDROID_BUILD_TOP. Nothing is written there. Exit status: 0 passed, 1 failures, 2 not run.
set -euo pipefail
cd "$(dirname "$0")/.."
tree=${ANDROID_BUILD_TOP:-../../..}
jdk=$tree/prebuilts/jdk/jdk21/linux-x86/bin
[ -x "$jdk/javac" ] || { echo "not run: no Android tree, set ANDROID_BUILD_TOP" >&2; exit 2; }
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
sources=app/src:handler/src
for path in external/junit/src/main/java external/hamcrest/hamcrest-core/src/main/java \
        libcore/json/src/main/java libcore/luni/src/main/java frameworks/libs/modules-utils/java \
        tools/platform-compat/java; do
    sources+=:$tree/$path
done
mapfile -t tests < <(find app/test handler/test -name '*Test.java' | sort)
# The compiler finds the classes that these use.
"$jdk/javac" -proc:none -nowarn -Xlint:-options -implicit:class -d "$out" -sourcepath "$sources" \
    "${tests[@]}" "$tree/external/junit/src/main/java/org/junit/runner/JUnitCore.java" \
    2> "$out/log" || { cat "$out/log" >&2; exit 1; }
mapfile -t classes < <(printf '%s\n' "${tests[@]}" | sed 's|^[^/]*/test/||; s|\.java$||' | tr / .)
"$jdk/java" -cp "$out" org.junit.runner.JUnitCore "${classes[@]}" > "$out/log" \
    || { grep -v '^\s*at \(org.junit\|java\.\|jdk\.\)' "$out/log" >&2; exit 1; }
grep '^OK' "$out/log"
