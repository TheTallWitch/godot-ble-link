#!/usr/bin/env bash
# Real Godot export and native plugin load on an installed iPhone simulator.
# The Bluetooth radio itself is intentionally unsupported in Simulator.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
godot="${GODOT_BIN:-godot}"
work="$(mktemp -d)"
booted_by_us=0
simulator=""
cleanup() {
    if [[ "$booted_by_us" == 1 ]]; then xcrun simctl shutdown "$simulator" || true; fi
    if [[ "${BLE_KEEP_SMOKE_FILES:-0}" == 0 ]]; then rm -rf "$work"; else echo "Smoke files: $work"; fi
}
trap cleanup EXIT
mkdir "$work/project" "$work/export"
cp -R "$root/addons" "$root/demo" "$root/project.godot" "$root/icon.svg" "$root/icon.svg.import" "$root/export_presets.cfg" "$work/project/"
python3 - "$work/project" <<'PY'
from pathlib import Path
import sys
root=Path(sys.argv[1])
p=root/"export_presets.cfg"
s=p.read_text().replace('application/app_store_team_id=""','application/app_store_team_id="AAAAAAAAAA"\napplication/export_project_only=true')
s=s.replace('application/bundle_identifier="io.blelink.demo"','application/bundle_identifier="io.blelink.demo.smoke"')
p.write_text(s)
p=root/"demo/main.gd"
s=p.read_text()
anchor='\t_say("Bluetooth: %s" % link.get_status())'
assert anchor in s, "Demo startup changed"
s=s.replace(anchor,anchor+'\n\tcall_deferred("_ios_simulator_smoke")',1)
s+='''
func _ios_simulator_smoke() -> void:
	if not OS.has_feature("ios") or not ClassDB.class_exists("BleLinkIOS") or link.get_status() != "unsupported":
		push_error("BLE_LINK_IOS_SIMULATOR_SMOKE_FAIL: extension not loaded or unexpected status")
		get_tree().quit(1)
		return
	link.prepare()
	var status: String = await link.status_changed
	var test_key := PackedByteArray()
	test_key.resize(32)
	if status != "unsupported" or link.start() or link.start_secure(test_key):
		push_error("BLE_LINK_IOS_SIMULATOR_SMOKE_FAIL: simulator transport incorrectly available")
		get_tree().quit(1)
		return
	print("BLE_LINK_IOS_SIMULATOR_SMOKE_PASS")
	get_tree().quit(0)
'''
p.write_text(s)
PY
"$godot" --headless --path "$work/project" --editor --import > "$work/import.log" 2>&1 || { tail -100 "$work/import.log"; exit 1; }
"$godot" --headless --path "$work/project" --export-debug iOS "$work/export/BLELink.ipa" > "$work/export.log" 2>&1 || { tail -100 "$work/export.log"; exit 1; }
if grep -E '^ERROR:|SCRIPT ERROR:' "$work/import.log" "$work/export.log"; then exit 1; fi
if [[ "${BLE_EXPORT_ONLY:-0}" == 1 ]]; then echo "Smoke project export passed"; exit 0; fi
simulator="${IOS_SIMULATOR_UDID:-$(xcrun simctl list devices available -j | python3 -c '
import json,sys
data=json.load(sys.stdin)["devices"]
for runtime,devices in sorted(data.items(),reverse=True):
    if "iOS-" not in runtime: continue
    for d in devices:
        if d["isAvailable"] and d["name"].startswith("iPhone"):
            print(d["udid"]); sys.exit(0)
raise SystemExit("No available iPhone simulator runtime/device")
')}"
[[ -n "$simulator" ]]
state="$(xcrun simctl list devices -j | python3 -c 'import json,sys; print(next(d["state"] for ds in json.load(sys.stdin)["devices"].values() for d in ds if d["udid"]==sys.argv[1]))' "$simulator")"
if [[ "$state" != Booted ]]; then
    xcrun simctl boot "$simulator"
    booted_by_us=1
fi
xcrun simctl bootstatus "$simulator" -b
xcodebuild -project "$work/export/BLELink.xcodeproj" -scheme BLELink -configuration Debug \
    -sdk iphonesimulator -destination "platform=iOS Simulator,id=$simulator" \
    -derivedDataPath "$work/derived" -jobs "${JOBS:-3}" CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO \
    build > "$work/build.log" 2>&1 || { tail -100 "$work/build.log"; exit 1; }
app="$work/derived/Build/Products/Debug-iphonesimulator/BLELink.app"
[[ -d "$app" ]]
bundle="io.blelink.demo.smoke"
[[ "$(/usr/libexec/PlistBuddy -c 'Print CFBundleIdentifier' "$app/Info.plist")" == "$bundle" ]]
xcrun simctl install "$simulator" "$app"
python3 - "$simulator" "$bundle" "$work" <<'PY'
import subprocess,sys,pathlib
simulator,bundle,work=sys.argv[1:]
log=pathlib.Path(work)/"run.log"
with log.open("wb") as out:
    try:
        result=subprocess.run(["xcrun","simctl","launch","--console","--terminate-running-process",simulator,bundle],
                                stdout=out,stderr=subprocess.STDOUT,timeout=90)
    except subprocess.TimeoutExpired:
        subprocess.run(["xcrun","simctl","terminate",simulator,bundle],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        raise SystemExit("Simulator app did not complete the smoke test before timeout")
text=log.read_text(errors="replace")
print(text[-12000:])
if result.returncode or "BLE_LINK_IOS_SIMULATOR_SMOKE_PASS" not in text or "BLE_LINK_IOS_SIMULATOR_SMOKE_FAIL" in text:
    raise SystemExit("Simulator native smoke failed")
PY
