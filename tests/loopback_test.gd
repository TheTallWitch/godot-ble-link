extends SceneTree
## Links two BleLinks through the desktop emulation in one process and checks the
## handshake, ordered whole messages, a large message, RPCs through BleMultiplayerPeer
## and disconnect reporting. Run: godot --headless --path . -s tests/loopback_test.gd

const TIMEOUT_MS := 20000

var failures: Array[String] = []


func _initialize() -> void:
	_run.call_deferred()


func _run() -> void:
	var a := _side("A")
	var b := _side("B")
	var a_link: BleLink = a.get_node("Link")
	var b_link: BleLink = b.get_node("Link")
	a_link.service_uuid = "0bdc4f63-6d1a-4d0e-9b55-%012d" % (Time.get_ticks_usec() % 1000000000000)
	b_link.service_uuid = a_link.service_uuid

	_check(a_link.start(BleLink.Mode.AUTO, "alpha".to_utf8_buffer()), "A starts")
	await _frames(3)
	_check(b_link.start(BleLink.Mode.AUTO, "beta".to_utf8_buffer()), "B starts")
	if not await _until(func() -> bool: return a_link.is_linked() and b_link.is_linked()):
		_finish("link never formed")
		return
	_check(a_link.is_host != b_link.is_host, "exactly one host")
	_check(a_link.peer_info.get_string_from_utf8() == "beta", "A sees B's info")
	_check(b_link.peer_info.get_string_from_utf8() == "alpha", "B sees A's info")

	var received: Array[PackedByteArray] = []
	b_link.message_received.connect(func(data: PackedByteArray) -> void: received.append(data))
	var big := PackedByteArray()
	big.resize(300 * 1024)
	for i in big.size():
		big[i] = (i * 7) % 256
	for i in 20:
		a_link.send(PackedByteArray([i]))
	a_link.send(big)
	if not await _until(func() -> bool: return received.size() == 21):
		_finish("messages missing: %d of 21" % received.size())
		return
	var ordered := true
	for i in 20:
		ordered = ordered and received[i] == PackedByteArray([i])
	_check(ordered, "small messages whole and in order")
	_check(received[20] == big, "300 KB message intact")
	_check(not a_link.send(_oversize()), "oversize message refused")

	var a_game: Node = a.get_node("Game")
	var b_game: Node = b.get_node("Game")
	get_multiplayer(a.get_path()).multiplayer_peer = BleMultiplayerPeer.new(a_link)
	get_multiplayer(b.get_path()).multiplayer_peer = BleMultiplayerPeer.new(b_link)
	if not await _until(func() -> bool: return a_game.peers.size() == 1 and b_game.peers.size() == 1):
		_finish("RPC peers never connected")
		return
	_check(a_game.peers[0] == (2 if a_link.is_host else 1), "A sees the right peer id")
	a_game.bump.rpc(5)
	b_game.bump.rpc(7)
	if not await _until(func() -> bool: return a_game.total == 12 and b_game.total == 12):
		_finish("RPC totals %d / %d, expected 12" % [a_game.total, b_game.total])
		return
	_check(true, "RPCs reach both sides")

	var reasons: Array[String] = []
	b_link.disconnected.connect(func(reason: String) -> void: reasons.append(reason))
	a_link.stop()
	if not await _until(func() -> bool: return not reasons.is_empty()):
		_finish("B never noticed A leaving")
		return
	_check(b_link.state == BleLink.State.IDLE, "B idle after A left")
	_finish("")


func _side(name: String) -> Node:
	var side := Node.new()
	side.name = name
	root.add_child(side)
	set_multiplayer(SceneMultiplayer.new(), side.get_path())
	var link := BleLink.new()
	link.name = "Link"
	side.add_child(link)
	var game: Node = preload("res://tests/rpc_counter.gd").new()
	game.name = "Game"
	side.add_child(game)
	return side


func _oversize() -> PackedByteArray:
	var data := PackedByteArray()
	data.resize(BleLink.MAX_MESSAGE + 1)
	return data


func _until(condition: Callable) -> bool:
	var deadline := Time.get_ticks_msec() + TIMEOUT_MS
	while not condition.call():
		if Time.get_ticks_msec() > deadline:
			return false
		await process_frame
	return true


func _frames(count: int) -> void:
	for i in count:
		await process_frame


func _check(ok: bool, what: String) -> void:
	print(("PASS  " if ok else "FAIL  ") + what)
	if not ok:
		failures.append(what)


func _finish(fatal: String) -> void:
	if not fatal.is_empty():
		failures.append(fatal)
		print("FAIL  " + fatal)
	print("loopback_test: %s" % ("PASSED" if failures.is_empty() else "FAILED (%d)" % failures.size()))
	quit(0 if failures.is_empty() else 1)
