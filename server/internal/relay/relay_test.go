package relay

import (
	"bytes"
	"encoding/binary"
	"net"
	"testing"
	"time"
)

func start(t *testing.T) (*Relay, *net.UDPAddr) {
	t.Helper()
	conn, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	r := New(conn, t.Logf)
	go r.Serve()
	t.Cleanup(func() { conn.Close() })
	return r, conn.LocalAddr().(*net.UDPAddr)
}

type game struct {
	t     *testing.T
	conn  *net.UDPConn
	relay *net.UDPAddr
	token [16]byte
}

func newGame(t *testing.T, relay *net.UDPAddr, token [16]byte) *game {
	conn, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { conn.Close() })
	return &game{t, conn, relay, token}
}

func (g *game) bind() uint64 {
	g.conn.WriteToUDP(append([]byte{Bind}, g.token[:]...), g.relay)
	p := g.recv()
	if p == nil || p[0] != Bound {
		g.t.Fatalf("no BOUND: %x", p)
	}
	return binary.LittleEndian.Uint64(p[1:])
}

func (g *game) send(to uint64, payload []byte) {
	p := append([]byte{Send}, g.token[:8]...)
	p = binary.LittleEndian.AppendUint64(p, to)
	g.conn.WriteToUDP(append(p, payload...), g.relay)
}

func (g *game) recv() []byte {
	buf := make([]byte, 2048)
	g.conn.SetReadDeadline(time.Now().Add(300 * time.Millisecond))
	n, _, err := g.conn.ReadFromUDP(buf)
	if err != nil {
		return nil
	}
	return buf[:n]
}

func TestRelay(t *testing.T) {
	r, addr := start(t)
	a := newGame(t, addr, r.Add(0xA, "ttt2-port-13-rollback"))
	b := newGame(t, addr, r.Add(0xB, "ttt2-port-13-rollback"))
	c := newGame(t, addr, r.Add(0xC, "ttt2-port-1")) // another game version
	if a.bind() != 0xA || b.bind() != 0xB || c.bind() != 0xC {
		t.Fatal("BOUND ids")
	}

	a.send(0xB, []byte("hello"))
	if p := b.recv(); p == nil || p[0] != Data || binary.LittleEndian.Uint64(p[1:]) != 0xA || !bytes.Equal(p[9:], []byte("hello")) {
		t.Fatalf("A -> B: %x", p)
	}
	b.send(0xA, []byte("back"))
	if p := a.recv(); p == nil || !bytes.Equal(p[9:], []byte("back")) {
		t.Fatalf("B -> A: %x", p)
	}

	// another game version, an unknown player, itself: UNREACHABLE (once a second), nothing delivered
	a.send(0xC, []byte("x"))
	if p := a.recv(); p == nil || p[0] != Unreachable || binary.LittleEndian.Uint64(p[1:]) != 0xC {
		t.Fatalf("to another version: %x", p)
	}
	if p := c.recv(); p != nil {
		t.Fatalf("C got a packet of another game version: %x", p)
	}
	a.send(0xC, []byte("x"))
	if p := a.recv(); p != nil {
		t.Fatalf("UNREACHABLE twice within a second: %x", p)
	}

	// a stranger with A's key but from another address: dropped
	s := newGame(t, addr, a.token)
	s.send(0xB, []byte("spoof"))
	if p := b.recv(); p != nil {
		t.Fatalf("spoofed packet delivered: %x", p)
	}
	// a wrong key from A's address: dropped
	bad := *a
	bad.token[0] ^= 0xFF
	bad.send(0xB, []byte("badkey"))
	if p := b.recv(); p != nil {
		t.Fatalf("wrong key delivered: %x", p)
	}

	// A reconnects (new token): the old token no longer binds, the new one does; B reaches A's new address
	a2 := newGame(t, addr, r.Add(0xA, "ttt2-port-13-rollback"))
	a.conn.WriteToUDP(append([]byte{Bind}, a.token[:]...), addr)
	if p := a.recv(); p != nil {
		t.Fatalf("old token bound: %x", p)
	}
	a2.bind()
	b.send(0xA, []byte("new"))
	if p := a2.recv(); p == nil || !bytes.Equal(p[9:], []byte("new")) {
		t.Fatalf("to the reconnected A: %x", p)
	}
	// Remove with the old token keeps the new one
	r.Remove(0xA, a.token)
	b.send(0xA, []byte("still"))
	if p := a2.recv(); p == nil {
		t.Fatal("Remove with an old token removed the new one")
	}
	r.Remove(0xA, a2.token)
	b.send(0xA, []byte("gone"))
	if p := a2.recv(); p != nil {
		t.Fatalf("removed player still gets packets: %x", p)
	}

	// too big
	b2 := newGame(t, addr, r.Add(0xD, "ttt2-port-13-rollback"))
	b2.bind()
	b.send(0xD, make([]byte, MaxPayload+1))
	if p := b2.recv(); p != nil {
		t.Fatal("oversized packet delivered")
	}
	b.send(0xD, make([]byte, MaxPayload))
	if p := b2.recv(); p == nil || len(p) != 9+MaxPayload {
		t.Fatalf("largest packet: %d bytes", len(p))
	}
}

func TestRateLimit(t *testing.T) {
	c := &client{tokens: packetBurst, bytes: byteBurst, filled: time.Unix(0, 0)}
	now := time.Unix(0, 0)
	n := 0
	for c.take(now, 100) {
		n++
	}
	if n != packetBurst {
		t.Fatalf("burst: %d packets", n)
	}
	now = now.Add(100 * time.Millisecond)
	n = 0
	for c.take(now, 100) {
		n++
	}
	if n != packetsPerSecond/10 {
		t.Fatalf("after 100 ms: %d packets, want %d", n, packetsPerSecond/10)
	}
}
