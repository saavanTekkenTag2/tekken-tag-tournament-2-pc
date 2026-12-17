// Device logins (phones without Steam), as server/internal/devauth checks them (PROTOCOL.md "Device logins"):
// ticket "dev1:<public key>:<unix seconds>:<nonce>:<signature>" (base64url without padding), ECDSA P-256 over
// "ttt2-dev1\n" + identity + "\n" + id (16 lowercase hex) + "\n" + seconds + "\n" + nonce.

export const Prefix = "dev1:";
export const Tag = 0x0c70n << 48n;
const MaxSkewMs = 5 * 60 * 1000;
const enc = new TextEncoder();

export function isDeviceId(id) { return (id & (0xffffn << 48n)) === Tag; }
export function isDeviceTicket(ticket) {
  if (ticket.length < Prefix.length) return false;
  for (let i = 0; i < Prefix.length; i++) if (ticket[i] !== Prefix.charCodeAt(i)) return false;
  return true;
}

export function b64urlDecode(s) {
  if (!/^[A-Za-z0-9_-]*$/.test(s)) return null;
  const pad = s.length % 4 === 2 ? "==" : s.length % 4 === 3 ? "=" : s.length % 4 === 1 ? null : "";
  if (pad === null) return null;
  const bin = atob(s.replace(/-/g, "+").replace(/_/g, "/") + pad);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}
export function b64urlEncode(bytes) {
  let bin = "";
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

export async function deviceId(pub) {
  const h = new Uint8Array(await crypto.subtle.digest("SHA-256", pub));
  let v = 0n;
  for (let i = 0; i < 6; i++) v = (v << 8n) | BigInt(h[i]);
  return Tag | v;
}

export function message(identity, id, unix, nonce) {
  return enc.encode(`ttt2-dev1\n${identity}\n${id.toString(16).padStart(16, "0")}\n${unix}\n${nonce}`);
}

// The identity a game signs its login for: "ttt2-" + base64url of the first 19 bytes of the server's fingerprint.
// Behind Cloudflare the TLS certificate is Cloudflare's (it changes), so the fingerprint is that of the host name the
// game connects to: SHA-256("ttt2-wss:" + host in lower case) - the same on both sides.
export async function identityFor(host) {
  const fp = new Uint8Array(await crypto.subtle.digest("SHA-256", enc.encode("ttt2-wss:" + host.toLowerCase())));
  return "ttt2-" + b64urlEncode(fp.subarray(0, 19));
}

export class DeviceVerifier {
  constructor(now = () => Date.now()) { this.seen = new Map(); this.now = now; }

  // Throws with the reason unless `ticket` (bytes) proves player id `peer` (BigInt) for this identity.
  async verify(ticket, peer, identity) {
    const text = new TextDecoder().decode(ticket);
    if (!text.startsWith(Prefix)) throw new Error("not a device login");
    const parts = text.slice(Prefix.length).split(":");
    if (parts.length !== 4) throw new Error("malformed device login");
    const pub = b64urlDecode(parts[0]);
    if (!pub || pub.length !== 65 || pub[0] !== 4) throw new Error("malformed device key");
    if (!/^-?[0-9]{1,12}$/.test(parts[1])) throw new Error("malformed device login time");
    const unix = Number(parts[1]);
    const nonce = b64urlDecode(parts[2]);
    if (!nonce || nonce.length !== 16) throw new Error("malformed device login nonce");
    const sig = b64urlDecode(parts[3]);
    if (!sig || sig.length !== 64) throw new Error("malformed device signature");
    if ((await deviceId(pub)) !== peer) throw new Error("device key is not this player's");
    const now = this.now();
    const at = unix * 1000;
    if (at < now - MaxSkewMs || at > now + MaxSkewMs) throw new Error("device login time is off (set the phone's clock automatically)");
    let key;
    try {
      key = await crypto.subtle.importKey("raw", pub, { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]);
    } catch {
      throw new Error("device key is not a P-256 point");
    }
    const ok = await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, sig, message(identity, peer, unix, parts[2]));
    if (!ok) throw new Error("device signature does not match");
    for (const [n, until] of this.seen) if (now > until) this.seen.delete(n);
    if (this.seen.has(parts[2])) throw new Error("device login used twice");
    this.seen.set(parts[2], at + MaxSkewMs + 60_000);
  }
}
