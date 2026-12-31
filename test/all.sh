#!/bin/bash
# SPDX-License-Identifier: MIT
#
# Run every check that needs no phone: test/all.sh
# Needs cargo with clippy, git and python3, and an Android tree for the Java code, see java.sh.
# Exit status: 0 passed, 1 failures, 2 some or all not run.
set -uo pipefail
cd "$(dirname "$0")/.." || exit 2
for tool in cargo cargo-clippy git python3; do
    command -v "$tool" > /dev/null || { echo "error: missing: $tool" >&2; exit 2; }
done
failed=0
check() {
    echo "== $1"; shift
    "$@" || failed=1
}
check "tests of the daemon" cargo test --quiet --locked --offline --manifest-path daemon/Cargo.toml
check "lints of the daemon" cargo clippy --quiet --locked --offline --manifest-path daemon/Cargo.toml --all-targets -- -D warnings
check "tests of the repository" python3 -B test/test_repository.py
echo "== tests of the Java code"
test/java.sh
case $? in 0) ;; 2) [ $failed != 0 ] || failed=2;; *) failed=1;; esac
case $failed in 0) echo "passed";; 2) echo "passed, but not everything was run";; *) echo "FAILED";; esac
exit $failed
