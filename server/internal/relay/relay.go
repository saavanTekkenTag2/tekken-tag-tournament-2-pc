// Package relay passes match traffic between the players of one server over UDP (PROTOCOL.md "Match relay"): for
// games that cannot reach each other over Steam P2P (the Android port), and for PC games playing them.
//
// A player logged in on the control connection (TLS) gets a 16-byte token in RELAY_INFO. Its game binds a UDP
// socket to the relay with that token (BIND, repeated every few seconds: it also keeps the phone's NAT mapping
// open), then sends packets to other players by player id. The relay forwards a packet only from the address a
// token was bound from, only to a bound player of the same game version, within a rate limit per player.
//
// Packets (little-endian):
//
//	C->S 1 BIND    token[16]
//	C->S 2 SEND    key[8] (the token's first 8 bytes), u64 to, payload (at most MaxPayload bytes)
//	S->C 0x81 BOUND       u64 own id
//	S->C 0x82 DATA        u64 from, payload
//	S->C 0x83 UNREACHABLE u64 to (not a bound player of this game version; at most once a second per target)
package relay

import (
	"crypto/rand"
	"crypto/subtle"
	"encoding/binary"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"time"
)

const (
	Bind        = 1
	Send        = 2
	Bound       = 0x81
	Data        = 0x82
	Unreachable = 0x83

	MaxPayload = 1200
	// Per player: rollback at 60 frames a second to up to 3 other PCs (2v2 pair play) with acks and resends.
	packetsPerSecond = 600
	packetBurst      = 1200
	bytesPerSecond   = 256 << 10
	byteBurst        = 512 << 10
)

type client struct {
	peer   uint64
	proto  string
	token  [16]byte
	addr   netip.AddrPort // zero until BIND
	tokens float64        // packet bucket
	bytes  float64        // byte bucket
	filled time.Time
	told   map[uint64]time.Time // UNREACHABLE sent, per target
}

// Relay is the server's UDP relay.
type Relay struct {
	conn *net.UDPConn
	logf func(string, ...any)
	now  func() time.Time

	mu      sync.Mutex
	byPeer  map[uint64]*client
	byToken map[[16]byte]*client
	byAddr  map[netip.AddrPort]*client

	packets, dropped atomic.Uint64
}

// New makes a relay on conn (call Serve to run it).
func New(conn *net.UDPConn, logf func(string, ...any)) *Relay {
	if logf == nil {
		logf = func(string, ...any) {}
	}
	return &Relay{conn: conn, logf: logf, now: time.Now,
		byPeer: map[uint64]*client{}, byToken: map[[16]byte]*client{}, byAddr: map[netip.AddrPort]*client{}}
}

// Port is the relay's UDP port.
func (r *Relay) Port() int { return r.conn.LocalAddr().(*net.UDPAddr).Port }

// Add lets player `peer` (logged in, game version proto) use the relay and gives its token. A player already
// there (a reconnect) gets a new token: the old one stops working.
func (r *Relay) Add(peer uint64, proto string) [16]byte {
	var t [16]byte
	if _, err := rand.Read(t[:]); err != nil {
		panic(err)
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	if old := r.byPeer[peer]; old != nil {
		r.dropLocked(old)
	}
	c := &client{peer: peer, proto: proto, token: t, tokens: packetBurst, bytes: byteBurst, filled: r.now(), told: map[uint64]time.Time{}}
	r.byPeer[peer] = c
	r.byToken[t] = c
	return t
}

// Remove takes the player with this token off the relay (its connection ended); a newer token stays.
func (r *Relay) Remove(peer uint64, token [16]byte) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if c := r.byPeer[peer]; c != nil && c.token == token {
		r.dropLocked(c)
	}
}

func (r *Relay) dropLocked(c *client) {
	delete(r.byPeer, c.peer)
	delete(r.byToken, c.token)
	if c.addr.IsValid() && r.byAddr[c.addr] == c {
		delete(r.byAddr, c.addr)
	}
}

// Counts: players on the relay, those bound, packets forwarded, packets dropped.
func (r *Relay) Counts() (players, bound int, forwarded, dropped uint64) {
	r.mu.Lock()
	players, bound = len(r.byPeer), len(r.byAddr)
	r.mu.Unlock()
	return players, bound, r.packets.Load(), r.dropped.Load()
}

// Serve forwards packets until the connection is closed.
func (r *Relay) Serve() error {
	buf := make([]byte, 2048)
	out := make([]byte, 0, 2048)
	for {
		n, from, err := r.conn.ReadFromUDPAddrPort(buf)
		if err != nil {
			if ne, ok := err.(net.Error); ok && ne.Timeout() {
				continue
			}
			return err
		}
		from = netip.AddrPortFrom(from.Addr().Unmap(), from.Port())
		out = r.handle(buf[:n], from, out[:0])
	}
}

func (r *Relay) handle(p []byte, from netip.AddrPort, out []byte) []byte {
	if len(p) < 1 {
		return out
	}
	switch p[0] {
	case Bind:
		if len(p) != 17 {
			return out
		}
		var t [16]byte
		copy(t[:], p[1:])
		r.mu.Lock()
		c := r.byToken[t]
		if c == nil {
			r.mu.Unlock()
			r.dropped.Add(1)
			return out
		}
		if c.addr != from {
			if c.addr.IsValid() && r.byAddr[c.addr] == c {
				delete(r.byAddr, c.addr)
			}
			if other := r.byAddr[from]; other != nil && other != c {
				other.addr = netip.AddrPort{} // that address is this player's now (a reused NAT port)
			}
			c.addr = from
			r.byAddr[from] = c
		}
		peer := c.peer
		r.mu.Unlock()
		out = append(out, Bound)
		out = binary.LittleEndian.AppendUint64(out, peer)
		r.conn.WriteToUDPAddrPort(out, from)
		return out
	case Send:
		if len(p) < 17 || len(p)-17 > MaxPayload {
			r.dropped.Add(1)
			return out
		}
		to := binary.LittleEndian.Uint64(p[9:17])
		now := r.now()
		r.mu.Lock()
		c := r.byAddr[from]
		if c == nil || subtle.ConstantTimeCompare(c.token[:8], p[1:9]) != 1 || !c.take(now, len(p)) {
			r.mu.Unlock()
			r.dropped.Add(1)
			return out
		}
		dst := r.byPeer[to]
		if dst == nil || !dst.addr.IsValid() || dst.proto != c.proto || dst == c {
			tell := now.Sub(c.told[to]) >= time.Second
			if tell {
				if len(c.told) > 64 {
					clear(c.told)
				}
				c.told[to] = now
			}
			r.mu.Unlock()
			r.dropped.Add(1)
			if tell {
				out = append(out, Unreachable)
				out = binary.LittleEndian.AppendUint64(out, to)
				r.conn.WriteToUDPAddrPort(out, from)
			}
			return out
		}
		target, fromPeer := dst.addr, c.peer
		r.mu.Unlock()
		out = append(out, Data)
		out = binary.LittleEndian.AppendUint64(out, fromPeer)
		out = append(out, p[17:]...)
		r.conn.WriteToUDPAddrPort(out, target)
		r.packets.Add(1)
		return out
	}
	return out
}

// take spends one packet of size n from the player's buckets (false: over the limit).
func (c *client) take(now time.Time, n int) bool {
	dt := now.Sub(c.filled).Seconds()
	c.filled = now
	c.tokens = min(packetBurst, c.tokens+dt*packetsPerSecond)
	c.bytes = min(byteBurst, c.bytes+dt*bytesPerSecond)
	if c.tokens < 1 || c.bytes < float64(n) {
		return false
	}
	c.tokens--
	c.bytes -= float64(n)
	return true
}
