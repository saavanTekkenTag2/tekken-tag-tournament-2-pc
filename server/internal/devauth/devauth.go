// Package devauth checks the logins of games without Steam (the Android port): a device key instead of a Steam
// Web API ticket (PROTOCOL.md "Device logins").
//
// Each install makes an ECDSA P-256 key pair once and keeps it. Its player id - what a Steam game's Steam ID is -
// is derived from the public key (DeviceID), so nobody can claim another player's id without that player's key,
// and the server needs no list of keys. The AUTH ticket blob is the text
//
//	dev1:<public key>:<unix seconds>:<nonce>:<signature>
//
// (base64url without padding; public key: the 65-byte uncompressed point; nonce: 16 random bytes; signature: r || s,
// 32 bytes each) over
//
//	"ttt2-dev1\n" + identity + "\n" + id as 16 hex digits + "\n" + unix seconds + "\n" + nonce
//
// where identity is the server's (internal/tlsid): a login made for one server is worthless at any other. The time
// must be within MaxSkew of the server's and a nonce is accepted once, so a login cannot be replayed either.
package devauth

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"fmt"
	"math/big"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Prefix starts a device login's ticket.
const Prefix = "dev1:"

// Tag is the top 16 bits of every device id (a Steam ID's top byte is 0x01: the two never meet).
const Tag uint64 = 0x0C70 << 48

// MaxSkew is how far a login's time may be from the server's.
const MaxSkew = 5 * time.Minute

var b64 = base64.RawURLEncoding

// IsDeviceID says whether id is a device id (not a Steam ID).
func IsDeviceID(id uint64) bool { return id&(0xFFFF<<48) == Tag }

// IsDeviceTicket says whether an AUTH ticket is a device login.
func IsDeviceTicket(ticket []byte) bool { return strings.HasPrefix(string(ticket), Prefix) }

// DeviceID is the player id of a public key (65-byte uncompressed P-256 point).
func DeviceID(pub []byte) uint64 {
	h := sha256.Sum256(pub)
	var v uint64
	for i := 0; i < 6; i++ {
		v = v<<8 | uint64(h[i])
	}
	return Tag | v
}

// Message is what a device signs for a login to the server with this identity.
func Message(identity string, id uint64, unix int64, nonce string) []byte {
	return []byte(fmt.Sprintf("ttt2-dev1\n%s\n%016x\n%d\n%s", identity, id, unix, nonce))
}

// Verifier checks device logins and remembers the nonces it accepted (for MaxSkew, each side of now).
type Verifier struct {
	mu   sync.Mutex
	seen map[string]time.Time // nonce -> when it can be forgotten
	now  func() time.Time
}

// New makes a Verifier.
func New() *Verifier { return &Verifier{seen: map[string]time.Time{}, now: time.Now} }

// Verify checks the ticket of a login claiming player id `peer` at the server with this identity.
func (v *Verifier) Verify(ticket []byte, peer uint64, identity string) error {
	if !IsDeviceTicket(ticket) {
		return errors.New("not a device login")
	}
	parts := strings.Split(string(ticket[len(Prefix):]), ":")
	if len(parts) != 4 {
		return errors.New("malformed device login")
	}
	pub, err := b64.DecodeString(parts[0])
	if err != nil || len(pub) != 65 || pub[0] != 4 {
		return errors.New("malformed device key")
	}
	unix, err := strconv.ParseInt(parts[1], 10, 64)
	if err != nil {
		return errors.New("malformed device login time")
	}
	nonce, err := b64.DecodeString(parts[2])
	if err != nil || len(nonce) != 16 {
		return errors.New("malformed device login nonce")
	}
	sig, err := b64.DecodeString(parts[3])
	if err != nil || len(sig) != 64 {
		return errors.New("malformed device signature")
	}
	if DeviceID(pub) != peer {
		return fmt.Errorf("device key is not player %016x's", peer)
	}
	now := v.now()
	at := time.Unix(unix, 0)
	if at.Before(now.Add(-MaxSkew)) || at.After(now.Add(MaxSkew)) {
		return fmt.Errorf("device login time %s is off by more than %s (set the phone's clock automatically)", at.UTC().Format(time.DateTime), MaxSkew)
	}
	x, y := elliptic.Unmarshal(elliptic.P256(), pub) // nil unless a point on the curve
	if x == nil {
		return errors.New("device key is not a P-256 point")
	}
	key := ecdsa.PublicKey{Curve: elliptic.P256(), X: x, Y: y}
	h := sha256.Sum256(Message(identity, peer, unix, parts[2]))
	r, s := new(big.Int).SetBytes(sig[:32]), new(big.Int).SetBytes(sig[32:])
	if !ecdsa.Verify(&key, h[:], r, s) {
		return errors.New("device signature does not match")
	}
	v.mu.Lock()
	defer v.mu.Unlock()
	for n, until := range v.seen {
		if now.After(until) {
			delete(v.seen, n)
		}
	}
	if _, used := v.seen[parts[2]]; used {
		return errors.New("device login used twice")
	}
	v.seen[parts[2]] = at.Add(MaxSkew + time.Minute)
	return nil
}
