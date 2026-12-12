#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
godot="${GODOT_BIN:-godot}"
run() {
    local log
    log="$(mktemp)"
    if ! timeout 120s "$godot" --headless --path "$root" "$@" 2>&1 | tee "$log"; then
        rm -f "$log"
        return 1
    fi
    if grep -Eq 'SCRIPT ERROR:|Parse Error:|^FAIL( |$)|FAILED \(' "$log"; then
        rm -f "$log"
        return 1
    fi
    rm -f "$log"
}
run --editor --import
run --script res://tests/loopback_test.gd
run --script res://tests/hardening_test.gd
