@tool
extends EditorPlugin
## Adds the Android library to Android exports. Requires Project > Export > Android >
## Gradle Build > Use Gradle Build, with the Android build template installed.

var _export: AndroidExport


func _enter_tree() -> void:
	_export = AndroidExport.new()
	add_export_plugin(_export)


func _exit_tree() -> void:
	remove_export_plugin(_export)
	_export = null


class AndroidExport extends EditorExportPlugin:
	func _get_name() -> String:
		return "BleLink"

	func _supports_platform(platform: EditorExportPlatform) -> bool:
		return platform is EditorExportPlatformAndroid

	func _get_android_libraries(_platform: EditorExportPlatform, _debug: bool) -> PackedStringArray:
		if not FileAccess.file_exists("res://addons/ble_link/bin/ble_link.aar"):
			push_error("BLE Link: Android AAR missing. Run plugin/gradlew :ble_link:copyToAddon before exporting.")
		return PackedStringArray(["ble_link/bin/ble_link.aar"])
