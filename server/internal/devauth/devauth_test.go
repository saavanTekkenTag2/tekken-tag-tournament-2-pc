package devauth

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"strconv"
	"testing"
	"time"
)

func login(t *testing.T, k *ecdsa.PrivateKey, identity string, peer uint64, at time.Time, nonce []byte) []byte {
	t.Helper()
	pub := elliptic.Marshal(elliptic.P256(), k.X, k.Y)
	n := b64.EncodeToString(nonce)
	h := sha256.Sum256(Message(identity, peer, at.Unix(), n))
	r, s, err := ecdsa.Sign(rand.Reader, k, h[:])
	if err != nil {
		t.Fatal(err)
	}
	sig := make([]byte, 64)
	r.FillBytes(sig[:32])
	s.FillBytes(sig[32:])
	return []byte(Prefix + b64.EncodeToString(pub) + ":" + strconv.FormatInt(at.Unix(), 10) + ":" + n + ":" + b64.EncodeToString(sig))
}

func TestVerify(t *testing.T) {
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	other, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	id := DeviceID(elliptic.Marshal(elliptic.P256(), k.X, k.Y))
	if !IsDeviceID(id) || IsDeviceID(0x0110000100000001) {
		t.Fatalf("device id tag: %016x", id)
	}
	now := time.Unix(1_800_000_000, 0)
	v := New()
	v.now = func() time.Time { return now }
	nonce := func(b byte) []byte { n := make([]byte, 16); n[0] = b; return n }

	if err := v.Verify(login(t, k, "ttt2-A", id, now, nonce(1)), id, "ttt2-A"); err != nil {
		t.Fatalf("good login refused: %v", err)
	}
	cases := []struct {
		name   string
		ticket []byte
		peer   uint64
		ident  string
	}{
		{"replayed nonce", login(t, k, "ttt2-A", id, now, nonce(1)), id, "ttt2-A"},
		{"other server", login(t, k, "ttt2-B", id, now, nonce(2)), id, "ttt2-A"},
		{"claims another id", login(t, other, "ttt2-A", id, now, nonce(3)), id, "ttt2-A"},
		{"steam id claimed", login(t, k, "ttt2-A", 0x0110000100000001, now, nonce(4)), 0x0110000100000001, "ttt2-A"},
		{"too old", login(t, k, "ttt2-A", id, now.Add(-10*time.Minute), nonce(5)), id, "ttt2-A"},
		{"too new", login(t, k, "ttt2-A", id, now.Add(10*time.Minute), nonce(6)), id, "ttt2-A"},
		{"garbage", []byte("dev1:x:y:z:w"), id, "ttt2-A"},
		{"steam ticket", []byte("14000000ABCDEF"), id, "ttt2-A"},
	}
	for _, c := range cases {
		if err := v.Verify(c.ticket, c.peer, c.ident); err == nil {
			t.Errorf("%s: accepted", c.name)
		}
	}
	// a flipped signature bit
	bad := login(t, k, "ttt2-A", id, now, nonce(7))
	bad[len(bad)-2] ^= 1
	if err := v.Verify(bad, id, "ttt2-A"); err == nil {
		t.Error("tampered signature accepted")
	}
	// nonces are forgotten after the window
	now = now.Add(20 * time.Minute)
	if err := v.Verify(login(t, k, "ttt2-A", id, now, nonce(1)), id, "ttt2-A"); err != nil {
		t.Fatalf("an old nonce again after the window: %v", err)
	}
	if len(v.seen) != 1 {
		t.Errorf("nonce cache not pruned: %d", len(v.seen))
	}
}
