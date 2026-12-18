// CATONIX Tekken 6 online services for the game's own ONLINE MODE (Android port, native/android/live.cpp):
//   WS   /t6/net?vip=<8 hex>&name=     the relay: a phone's datagrams to another phone's 240.x address
//   POST /t6/live/create {id, vip, key, name, flags, pub, priv, ctx:{id:value}, props:{id:hex}}
//   POST /t6/live/delete {id}   /t6/live/join {id, n}   /t6/live/leave {id, n}   /t6/live/state {id, ingame}
//   GET  /t6/live/search?vip=   lines "S id vip key pub priv filled_pub filled_priv name", "C id v", "P id hex"
//   GET  /t6/live/get?id=       the host's vip
// A session is listed while its host's relay connection is open.
//
// Relay frames (binary WebSocket messages, several per message):
//   from a phone: len(2, big endian) dst_vip(4) dst_port(2) src_port(2) payload   (len counts from dst_vip)
//   to a phone:   len(2) src_vip(4) src_port(2) dst_port(2) payload
const kMaxSessions = 500;
const kMaxPayload = 1400;
const kHoldMs = 15000; // a phone whose relay dropped keeps its place (and its sessions) this long
const kHoldMessages = 256; // datagram messages kept for it meanwhile

export class LiveCore {
  constructor(now = () => Date.now()) {
    this.now = now;
    this.peers = new Map(); // vip -> {ws, name, since}
    this.sessions = new Map(); // id -> {id, vip, key, name, flags, pub, priv, fpub, fpriv, ctx, props, ingame, at}
    this.stats = { frames: 0, bytes: 0 };
  }

  // a phone's relay connection
  // run: a random id per app launch; a new launch's sessions replace the old launch's (left listed when an app is
  // closed without its relay closing), a reconnect of the same launch keeps them
  open(ws, vip, name, run = "") {
    const old = this.peers.get(vip);
    if (old && old.ws && old.ws !== ws) { try { old.ws.close(1000, "replaced"); } catch {} }
    if (!old || old.run !== run) for (const [id, s] of this.sessions) if (s.vip === vip) this.sessions.delete(id);
    const held = old && old.run === run ? old.held : [];
    this.peers.set(vip, { ws, name, run, since: this.now(), gone: 0, held: [] });
    for (const m of held) { try { ws.send(m); } catch {} } // what arrived while it was reconnecting
  }

  // a dropped relay keeps the phone's place for kHoldMs (mobile networks and server restarts drop it briefly)
  close(ws, vip) {
    const p = this.peers.get(vip);
    if (!p || p.ws !== ws) return;
    p.ws = null;
    p.gone = this.now();
  }

  expire() {
    const now = this.now();
    for (const [vip, p] of this.peers) {
      if (p.ws || now - p.gone < kHoldMs) continue;
      this.peers.delete(vip);
      for (const [id, s] of this.sessions) if (s.vip === vip) this.sessions.delete(id);
    }
  }

  connected(vip) {
    const p = this.peers.get(vip);
    return !!p && (!!p.ws || this.now() - p.gone < kHoldMs);
  }

  // datagrams from vip: each goes to its destination's connection, with the sender's address
  relay(vip, bytes) {
    const src = hexBytes(vip);
    const out = new Map(); // dst vip -> array of frames
    for (let at = 0; at + 10 <= bytes.length;) {
      const len = (bytes[at] << 8) | bytes[at + 1];
      if (len < 8 || len - 8 > kMaxPayload || at + 2 + len > bytes.length) break;
      const dst = toHex(bytes.subarray(at + 2, at + 6));
      const f = new Uint8Array(2 + len);
      f[0] = bytes[at]; f[1] = bytes[at + 1];
      f.set(src, 2);
      f[6] = bytes[at + 8]; f[7] = bytes[at + 9]; // the sender's port
      f[8] = bytes[at + 6]; f[9] = bytes[at + 7]; // the destination port
      f.set(bytes.subarray(at + 10, at + 2 + len), 10);
      if (!out.has(dst)) out.set(dst, []);
      out.get(dst).push(f);
      at += 2 + len;
    }
    for (const [dst, frames] of out) {
      const p = this.peers.get(dst);
      if (!p) continue;
      let n = 0;
      for (const f of frames) n += f.length;
      const msg = new Uint8Array(n);
      let o = 0;
      for (const f of frames) { msg.set(f, o); o += f.length; }
      if (!p.ws) {
        if (this.now() - p.gone < kHoldMs && p.held.length < kHoldMessages) p.held.push(msg);
        continue;
      }
      try { p.ws.send(msg); } catch {}
      this.stats.frames += frames.length;
      this.stats.bytes += n;
    }
  }

  // the session API: [status, body]
  request(method, path, query, body) {
    this.expire();
    if (method === "POST" && path === "/t6/live/create") {
      const b = body || {};
      if (!/^[0-9a-f]{16}$/.test(b.id || "") || !/^[0-9a-f]{8}$/.test(b.vip || "") || !/^[0-9a-f]{32}$/.test(b.key || ""))
        return [400, "bad session"];
      if (!this.connected(b.vip)) return [409, "relay not connected"];
      if (this.sessions.size >= kMaxSessions && !this.sessions.has(b.id)) return [503, "full"];
      const ctx = {}, props = {};
      for (const [k, v] of Object.entries(b.ctx || {})) if (/^\d+$/.test(k)) ctx[k] = Number(v) >>> 0;
      for (const [k, v] of Object.entries(b.props || {})) if (/^\d+$/.test(k) && /^[0-9a-f]{0,16}$/.test(v)) props[k] = v;
      this.sessions.set(b.id, {
        id: b.id, vip: b.vip, key: b.key, name: String(b.name || "PLAYER").slice(0, 20).replace(/[\r\n]/g, " "),
        flags: Number(b.flags) >>> 0, pub: Math.min(Number(b.pub) >>> 0, 16), priv: Math.min(Number(b.priv) >>> 0, 16),
        fpub: 1, fpriv: 0, ctx, props, ingame: false, at: this.now(),
      });
      return [200, "ok"];
    }
    const s = body && body.id ? this.sessions.get(body.id) : null;
    if (method === "POST" && path === "/t6/live/delete") { if (body) this.sessions.delete(body.id); return [200, "ok"]; }
    if (method === "POST" && path === "/t6/live/join") { if (s) s.fpub = Math.min(s.pub, s.fpub + (Number(body.n) || 1)); return [200, "ok"]; }
    if (method === "POST" && path === "/t6/live/leave") { if (s) s.fpub = Math.max(1, s.fpub - (Number(body.n) || 1)); return [200, "ok"]; }
    if (method === "POST" && path === "/t6/live/state") { if (s) s.ingame = !!body.ingame; return [200, "ok"]; }
    if (method === "GET" && path === "/t6/live/get") {
      const g = this.sessions.get(query.get("id") || "");
      return g ? [200, g.vip] : [404, ""];
    }
    if (method === "GET" && path === "/t6/live/search") {
      const me = query.get("vip") || "";
      const lines = [];
      for (const x of this.sessions.values()) {
        if (x.vip === me || x.fpub >= x.pub || !this.connected(x.vip)) continue;
        lines.push(`S ${x.id} ${x.vip} ${x.key} ${x.pub} ${x.priv} ${x.fpub} ${x.fpriv} ${x.name}`);
        for (const [k, v] of Object.entries(x.ctx)) lines.push(`C ${k} ${v}`);
        for (const [k, v] of Object.entries(x.props)) lines.push(`P ${k} ${v}`);
        if (lines.length > 400) break;
      }
      return [200, lines.join("\n")];
    }
    return [404, "not found"];
  }

  info() {
    this.expire();
    return { players: this.peers.size, sessions: this.sessions.size, relayed: this.stats };
  }
}

function toHex(b) {
  let s = "";
  for (const x of b) s += x.toString(16).padStart(2, "0");
  return s;
}

function hexBytes(h) {
  const b = new Uint8Array(h.length / 2);
  for (let i = 0; i < b.length; i++) b[i] = parseInt(h.substr(i * 2, 2), 16);
  return b;
}
