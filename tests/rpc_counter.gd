extends Node
## RPC target for loopback_test.gd.

var total := 0
var peers: Array[int] = []


func _ready() -> void:
	multiplayer.peer_connected.connect(func(id: int) -> void: peers.append(id))


@rpc("any_peer", "call_local", "reliable")
func bump(amount: int) -> void:
	total += amount
