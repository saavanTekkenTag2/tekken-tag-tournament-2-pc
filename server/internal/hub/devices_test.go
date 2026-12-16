package hub

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"net"
	"strconv"
	"testing"
	"time"

	"ttt2-server/internal/config"
	"ttt2-server/internal/devauth"
	"ttt2-server/internal/relay"
	"ttt2-server/internal/wire"
)

// phone is a game without Steam: its device key and the id it gives.
type phone struct {
	key *ecdsa.PrivateKey
	id  uint64
}

func newPhone(t *testing.T) phone {
	k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	return phone{k, devauth.DeviceID(elliptic.Marshal(elliptic.P256(), k.X, k.Y))}
}

// ticket is the AUTH ticket of a device login to the server with this identity (as the Android game makes it).
func (p phone) ticket(t *testing.T, identity string) []byte {
	b64 := base64.RawURLEncoding
	nonce := make([]byte, 16)
	rand.Read(nonce)
	n := b64.EncodeToString(nonce)
	now := time.Now().Unix()
	h := sha256.Sum256(devauth.Message(identity, p.id, now, n))
	r, s, err := ecdsa.Sign(rand.Reader, p.key, h[:])
	if err != nil {
		t.Fatal(err)
	}
	sig := make([]byte, 64)
	r.FillBytes(sig[:32])
	s.FillBytes(sig[32:])
	return []byte(devauth.Prefix + b64.EncodeToString(elliptic.Marshal(elliptic.P256(), p.key.X, p.key.Y)) + ":" +
		strconv.FormatInt(now, 10) + ":" + n + ":" + b64.EncodeToString(sig))
}

// startRelayed starts a hub with the match relay on.
func startRelayed(t *testing.T, cfg config.Config, v Verifier) (*server, *relay.Relay) {
	rc, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { rc.Close() })
	r := relay.New(rc, t.Logf)
	go r.Serve()
	return startSetup(t, cfg, v, func(h *Hub) { h.SetRelay(r) }), r
}

// relayLogin logs in and reads WELCOME then RELAY_INFO: the WELCOME flags, the relay port and token.
func relayLogin(t *testing.T, s *server, peer uint64, ticket []byte) (net.Conn, uint8, uint16, [16]byte) {
	t.Helper()
	c, typ, r := s.handshake(t, hello, auth(peer, "phone", ticket, ""))
	if typ != wire.Welcome {
		code, text := r.U32(), r.Str()
		t.Fatalf("WELCOME expected, got %d (%d %q)", typ, code, text)
	}
	if got := r.U64(); got != peer {
		t.Fatalf("WELCOME id %016x, want %016x", got, peer)
	}
	flags := r.U8()
	var tok [16]byte
	var port uint16
	if flags&64 != 0 {
		typ, payload, err := wire.ReadFrame(c)
		if err != nil || typ != wire.RelayInfo || len(payload) != 18 {
			t.Fatalf("RELAY_INFO expected: %d %x %v", typ, payload, err)
		}
		port = binary.LittleEndian.Uint16(payload)
		copy(tok[:], payload[2:])
	}
	return c, flags, port, tok
}

func TestDeviceLoginsAndRelay(t *testing.T) {
	cfg := config.Default()
	cfg.AllowDeviceLogins = true // no Steam key, no trust: phones only
	s, _ := startRelayed(t, cfg, nil)
	a, b := newPhone(t), newPhone(t)
	identity := s.id.SteamIdentity()

	ca, fa, port, tokA := relayLogin(t, s, a.id, a.ticket(t, identity))
	if fa&1 == 0 || fa&64 == 0 {
		t.Fatalf("phone WELCOME flags %02x: want checked (1) and relayed (64)", fa)
	}
	_, _, _, tokB := relayLogin(t, s, b.id, b.ticket(t, identity))

	// both bind, then A's packet reaches B through the relay, marked as A's
	relayAddr := &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: int(port)}
	ua, _ := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	ub, _ := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	defer ua.Close()
	defer ub.Close()
	read := func(u *net.UDPConn) []byte {
		buf := make([]byte, 2048)
		u.SetReadDeadline(time.Now().Add(time.Second))
		n, _, err := u.ReadFromUDP(buf)
		if err != nil {
			return nil
		}
		return buf[:n]
	}
	ua.WriteToUDP(append([]byte{relay.Bind}, tokA[:]...), relayAddr)
	ub.WriteToUDP(append([]byte{relay.Bind}, tokB[:]...), relayAddr)
	if p := read(ua); p == nil || p[0] != relay.Bound {
		t.Fatalf("A not bound: %x", p)
	}
	if p := read(ub); p == nil || p[0] != relay.Bound {
		t.Fatalf("B not bound: %x", p)
	}
	pkt := append([]byte{relay.Send}, tokA[:8]...)
	pkt = binary.LittleEndian.AppendUint64(pkt, b.id)
	ua.WriteToUDP(append(pkt, "frame 1"...), relayAddr)
	if p := read(ub); p == nil || p[0] != relay.Data || binary.LittleEndian.Uint64(p[1:]) != a.id || string(p[9:]) != "frame 1" {
		t.Fatalf("B got %x", p)
	}

	// A leaves: its token stops working at once
	ca.Close()
	time.Sleep(200 * time.Millisecond)
	ua.WriteToUDP(append([]byte{relay.Bind}, tokA[:]...), relayAddr)
	if p := read(ua); p != nil {
		t.Fatalf("a closed connection's token still binds: %x", p)
	}

	// refusals: a Steam login on a phones-only server, a device id without a device login, a login made for another
	// server, the same login twice
	refused := func(name string, peer uint64, ticket []byte) {
		t.Helper()
		_, typ, _ := s.handshake(t, hello, auth(peer, "x", ticket, ""))
		if typ != wire.Error {
			t.Errorf("%s: accepted (frame %d)", name, typ)
		}
	}
	refused("steam login", 0x0110000100000001, nil)
	refused("device id, no key", newPhone(t).id, nil)
	c := newPhone(t)
	refused("another server's login", c.id, c.ticket(t, "ttt2-somewhere-else"))
	tk := c.ticket(t, identity)
	cc, _, _, _ := relayLogin(t, s, c.id, tk)
	cc.Close()
	time.Sleep(100 * time.Millisecond)
	refused("replayed login", c.id, tk)
}

func TestDeviceLoginsOff(t *testing.T) {
	s := start(t, trusting(), nil) // a Steam server of before: no phones, no relay
	p := newPhone(t)
	_, typ, _ := s.handshake(t, hello, auth(p.id, "phone", p.ticket(t, s.id.SteamIdentity()), ""))
	if typ != wire.Error {
		t.Fatalf("phone let in on a server without device logins (frame %d)", typ)
	}
	// Steam players there see no relay flag and no RELAY_INFO
	cl, flags := s.loginOld(t, 0x0110000100000005, "pc")
	if flags&64 != 0 {
		t.Fatalf("relay flag without a relay: %02x", flags)
	}
	_ = cl
}

func TestMixedServer(t *testing.T) {
	// trusting Steam IDs and taking phones, relay on: a PC and a phone reach each other
	cfg := trusting()
	cfg.AllowDeviceLogins = true
	s, _ := startRelayed(t, cfg, nil)
	ph := newPhone(t)
	_, fp, _, _ := relayLogin(t, s, ph.id, ph.ticket(t, s.id.SteamIdentity()))
	_, fc, _, _ := relayLogin(t, s, 0x0110000100000009, nil)
	if fp&64 == 0 || fc&64 == 0 {
		t.Fatalf("relay flags: phone %02x pc %02x", fp, fc)
	}
	if fc&1 != 0 {
		t.Fatalf("an unchecked Steam ID marked checked: %02x", fc)
	}
}
