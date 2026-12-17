// Frames of server/PROTOCOL.md (little-endian; strings u16 length + UTF-8, blobs u32 length + bytes), and the frame
// types this server adds for games without Steam P2P (PROTOCOL.md "Cloudflare server").

export const T = {
  // C->S
  Hello: 1, Auth: 2, Ping: 3, SessionPut: 4, SessionDel: 5, SessionList: 6, SessionGet: 7, InviteSend: 8,
  PeerCheck: 14, XuidNames: 15,
  P2PSignal: 21, // u64 to, blob: direct-connection signalling (opaque to the server)
  RelaySend: 22, // u64 to, payload: a match packet for the server to pass on
  // S->C
  Welcome: 101, Error: 102, Pong: 103, ListResult: 104, GetResult: 105, Invite: 106, Notice: 109,
  PeerResult: 112, NamesResult: 113,
  P2PSignalIn: 116, // u64 from, blob
  RelayData: 117, // u64 from, payload
};

export const Err = {
  Protocol: 1, GameVersion: 2, Full: 3, Password: 4, Auth: 5, Banned: 6, Duplicate: 7, Malformed: 8, Maintenance: 9,
};

export const ProtocolVersion = 2;

const enc = new TextEncoder();
const dec = new TextDecoder("utf-8", { fatal: false });

export class ShortError extends Error {}

export class Reader {
  constructor(bytes) {
    this.b = bytes;
    this.v = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    this.at = 0;
    this.bad = false;
  }
  need(n) {
    if (this.bad || this.at + n > this.b.length) {
      this.bad = true;
      return false;
    }
    return true;
  }
  u8() { if (!this.need(1)) return 0; return this.b[this.at++]; }
  u16() { if (!this.need(2)) return 0; const x = this.v.getUint16(this.at, true); this.at += 2; return x; }
  u32() { if (!this.need(4)) return 0; const x = this.v.getUint32(this.at, true); this.at += 4; return x; }
  u64() { if (!this.need(8)) return 0n; const x = this.v.getBigUint64(this.at, true); this.at += 8; return x; }
  bytes(n) { if (!this.need(n)) return new Uint8Array(0); const x = this.b.subarray(this.at, this.at + n); this.at += n; return x; }
  str() { const n = this.u16(); return dec.decode(this.bytes(n)); }
  blob() { const n = this.u32(); return this.bytes(n); }
  rest() { const x = this.b.subarray(this.at); this.at = this.b.length; return x; }
  left() { return this.b.length - this.at; }
}

export class Writer {
  constructor() { this.parts = []; this.size = 0; }
  push(u8) { this.parts.push(u8); this.size += u8.length; return this; }
  u8(x) { return this.push(Uint8Array.of(x & 0xff)); }
  u16(x) { const b = new Uint8Array(2); new DataView(b.buffer).setUint16(0, x, true); return this.push(b); }
  u32(x) { const b = new Uint8Array(4); new DataView(b.buffer).setUint32(0, x >>> 0, true); return this.push(b); }
  u64(x) { const b = new Uint8Array(8); new DataView(b.buffer).setBigUint64(0, BigInt.asUintN(64, BigInt(x)), true); return this.push(b); }
  str(s) { const u = enc.encode(s); return this.u16(u.length).push(u); }
  blob(u) { return this.u32(u.length).push(u); }
  raw(u) { return this.push(u); }
  bytes() {
    const out = new Uint8Array(this.size);
    let at = 0;
    for (const p of this.parts) { out.set(p, at); at += p.length; }
    return out;
  }
}

// One whole frame: u32 size (type byte + payload), u8 type, payload.
export function frame(type, payload = new Uint8Array(0)) {
  const out = new Uint8Array(5 + payload.length);
  new DataView(out.buffer).setUint32(0, 1 + payload.length, true);
  out[4] = type;
  out.set(payload, 5);
  return out;
}

// Reassembles frames from a byte stream that arrives in arbitrary pieces (WebSocket messages).
export class FrameStream {
  constructor(maxFrame) { this.buf = new Uint8Array(0); this.max = maxFrame; }
  // Appends bytes; returns the complete frames ([type, payload]) now available. Throws on an oversized frame.
  push(chunk) {
    const joined = new Uint8Array(this.buf.length + chunk.length);
    joined.set(this.buf, 0);
    joined.set(chunk, this.buf.length);
    const frames = [];
    let at = 0;
    while (joined.length - at >= 4) {
      const size = new DataView(joined.buffer, joined.byteOffset + at, 4).getUint32(0, true);
      if (size < 1 || size > this.max) throw new ShortError(`frame of ${size} bytes`);
      if (joined.length - at - 4 < size) break;
      frames.push([joined[at + 4], joined.slice(at + 5, at + 4 + size)]);
      at += 4 + size;
    }
    this.buf = joined.slice(at);
    return frames;
  }
}

// A token bucket: `rate` a second, at most `burst` saved.
export class Bucket {
  constructor() { this.tokens = -1; this.at = 0; }
  take(rate, burst, now) {
    if (this.tokens < 0) { this.tokens = burst; this.at = now; }
    this.tokens = Math.min(burst, this.tokens + ((now - this.at) / 1000) * rate);
    this.at = now;
    if (this.tokens < 1) return false;
    this.tokens -= 1;
    return true;
  }
}

export function hex16(x) { return BigInt.asUintN(64, BigInt(x)).toString(16).toUpperCase().padStart(16, "0"); }
