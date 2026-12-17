// The whole server state in one Durable Object (one object keeps it within the Workers Free plan: about 10,800 of the
// 13,000 GB-s a day while players are on). The game's control connection is the byte stream of PROTOCOL.md frames,
// carried in WebSocket binary messages (wss://<host>/ws). Rooms, invites and peer checks behave as the Go server's
// (server/internal/hub); matches run phone to phone (P2P_SIGNAL carries the games' connection attempts) or, where that
// fails, through RELAY_SEND / RELAY_DATA on this connection.
import { T, Err, ProtocolVersion, Reader, Writer, FrameStream, Bucket, frame, hex16 } from "./wire.js";
import { checkRecord, Arbitrated } from "./record.js";
import { DeviceVerifier, isDeviceTicket, isDeviceId, identityFor } from "./devauth.js";

const preAuthFrame = 16 << 10, postAuthFrame = 256 << 10;
const loginTimeoutMs = 10_000, idleTimeoutMs = 30_000;
const maxSessionsEach = 4, maxListResults = 64, maxListBytes = 256 << 10;
const maxRelayPayload = 1200, maxSignal = 2048;

// WELCOME flags (PROTOCOL.md): bit 0 checked identity; bit 7: P2P_SIGNAL and RELAY_SEND on this connection.
export const FlagChecked = 1, FlagWsRelay = 128;

export function cleanName(s) {
  let out = "", space = false;
  for (const ch of s) {
    if (ch === " ") { space = out.length > 0; continue; }
    if (!/^[A-Za-z0-9]$/.test(ch)) continue;
    if (out.length >= 15) break;
    if (space && out.length < 14) out += " ";
    space = false;
    out += ch;
  }
  return out || "PLAYER";
}

class Conn {
  constructor(ws, now) {
    this.ws = ws;
    this.stream = new FrameStream(preAuthFrame);
    this.state = "hello"; // hello -> auth -> (verifying) -> in -> closed
    this.opened = now;
    this.last = now;
    this.peer = 0n;
    this.name = "";
    this.proto = "";
    this.device = false;
    this.verified = false;
    this.queue = Promise.resolve(); // frames handled in order (AUTH awaits WebCrypto)
    this.b = { puts: new Bucket(), lists: new Bucket(), invites: new Bucket(), peerChecks: new Bucket(), names: new Bucket(),
      signals: new Bucket(), relay: new Bucket(), relayBytes: new Bucket() };
  }
}

// The hub's logic, apart from Cloudflare's classes (tests drive it with fake sockets).
export class HubCore {
  constructor(env = {}, now = () => Date.now(), log = () => {}) {
    this.env = env;
    this.now = now;
    this.log = log;
    this.conns = new Set();
    this.players = new Map(); // peer -> Conn
    this.sessions = new Map(); // id -> { id, host: Conn, record, info, created }
    this.inviteRate = new Map(); // target peer -> Bucket
    this.devices = new DeviceVerifier(now);
    this.identity = null;
    this.protocols = (env.PROTOCOLS || "ttt2-port-13-rollback").split(",").map((s) => s.trim()).filter(Boolean);
    this.maxPlayers = Number(env.MAX_PLAYERS || 500);
    this.trustSteam = env.TRUST_STEAM_IDS === "true";
    this.relayOn = env.RELAY !== "off";
  }

  async setHost(host) { if (!this.identity) this.identity = await identityFor(host); }

  open(ws) {
    const c = new Conn(ws, this.now());
    this.conns.add(c);
    return c;
  }

  send(c, type, payload) {
    if (c.state === "closed") return;
    try { c.ws.send(frame(type, payload)); } catch { this.close(c, 1011, "send failed"); }
  }

  refuse(c, code, text) {
    this.send(c, T.Error, new Writer().u32(code).str(text).bytes());
    this.close(c, 1000, "refused");
  }

  close(c, code = 1000, reason = "") {
    if (c.state === "closed") return;
    c.state = "closed";
    this.conns.delete(c);
    if (c.peer && this.players.get(c.peer) === c) {
      this.players.delete(c.peer);
      this.inviteRate.delete(c.peer);
      for (const [id, s] of this.sessions) if (s.host === c) this.sessions.delete(id);
      this.log(`player ${c.name} (${hex16(c.peer)}) left`);
    }
    try { c.ws.close(code, reason); } catch {}
  }

  // Bytes from the game (one WebSocket message: any piece of the frame stream).
  message(c, bytes) {
    if (c.state === "closed") return c.queue;
    c.last = this.now();
    let frames;
    try {
      frames = c.stream.push(bytes);
    } catch {
      this.close(c, 1009, "frame too large");
      return c.queue;
    }
    for (const [type, payload] of frames) {
      c.queue = c.queue.then(() => (c.state === "closed" ? undefined : this.frame(c, type, payload))).catch((e) => {
        this.log(`connection closed: ${e && e.message}`);
        this.close(c, 1002, "bad frame");
      });
    }
    return c.queue;
  }

  // Every 10 s: logins that take too long and connections that stopped pinging.
  sweep() {
    const now = this.now();
    for (const c of [...this.conns]) {
      if (c.state !== "in" && now - c.opened > loginTimeoutMs) this.close(c, 1008, "login timeout");
      else if (c.state === "in" && now - c.last > idleTimeoutMs) this.close(c, 1001, "idle");
    }
  }

  async frame(c, type, payload) {
    const r = new Reader(payload);
    const now = this.now();
    if (c.state === "hello") {
      if (type !== T.Hello) return this.refuse(c, Err.Malformed, "HELLO expected");
      const version = r.u16(), proto = r.str();
      r.str();
      if (r.bad || version !== ProtocolVersion) return this.refuse(c, Err.Protocol, `This server speaks protocol ${ProtocolVersion}.`);
      if (!this.protocols.includes(proto)) return this.refuse(c, Err.GameVersion, `This server needs game version ${this.protocols.join(" or ")}.`);
      c.proto = proto;
      c.state = "auth";
      return;
    }
    if (c.state === "auth") {
      if (type !== T.Auth) return this.refuse(c, Err.Malformed, "AUTH expected");
      const peer = r.u64(), name = r.str(), ticket = r.blob();
      r.str(); // password: this server has none
      if (r.bad || peer === 0n || ticket.length > 5120) return this.refuse(c, Err.Malformed, "Malformed login.");
      c.state = "verifying";
      if (isDeviceTicket(ticket)) {
        try {
          await this.devices.verify(ticket, peer, this.identity);
        } catch (e) {
          this.log(`device login for ${hex16(peer)} refused: ${e.message}`);
          return this.refuse(c, Err.Auth, "The server could not confirm your device. Check that the phone's date and time are set automatically.");
        }
        c.device = c.verified = true;
      } else if (isDeviceId(peer)) {
        return this.refuse(c, Err.Auth, "Malformed login.");
      } else if (!this.trustSteam) {
        return this.refuse(c, Err.Auth, "This server takes the Android version only for now.");
      }
      if (c.state === "closed") return;
      const old = this.players.get(peer);
      if (old && !c.verified) return this.refuse(c, Err.Duplicate, "This player is already connected to the server.");
      if (!old && this.players.size >= this.maxPlayers) return this.refuse(c, Err.Full, "The server is full.");
      if (old) {
        this.log(`player ${old.name} reconnected: closing the old connection`);
        this.close(old, 1000, "replaced");
      }
      c.peer = peer;
      c.name = cleanName(name);
      c.state = "in";
      c.stream.max = postAuthFrame;
      this.players.set(peer, c);
      this.log(`player ${c.name} (${hex16(peer)}) joined (${c.device ? "phone" : "Steam, unchecked"}); ${this.players.size} online`);
      let flags = 0;
      if (c.verified) flags |= FlagChecked;
      if (this.relayOn) flags |= FlagWsRelay;
      const w = new Writer().u64(peer).u8(flags).str(this.env.NAME || "CATONIX Online").str(this.env.REGION || "asia").str(this.env.MOTD || "Welcome!");
      this.send(c, T.Welcome, w.bytes());
      return;
    }
    if (c.state !== "in") return;

    switch (type) {
      case T.Ping: {
        const nonce = r.u64();
        if (r.bad) throw new Error("bad PING");
        return this.send(c, T.Pong, new Writer().u64(nonce).bytes());
      }
      case T.SessionPut: {
        const rec = r.blob();
        if (r.bad || r.left()) throw new Error("bad SESSION_PUT");
        if (!c.b.puts.take(4, 8, now)) return;
        const info = checkRecord(rec, c.peer);
        const cur = this.sessions.get(info.id);
        if (cur && cur.host !== c) throw new Error("session belongs to another player");
        if (!cur) {
          let owned = 0;
          for (const s of this.sessions.values()) if (s.host === c) owned++;
          if (owned >= maxSessionsEach) throw new Error("too many sessions");
        }
        this.sessions.set(info.id, { id: info.id, host: c, record: rec.slice(), info, created: cur ? cur.created : now, updated: now });
        return;
      }
      case T.SessionDel: {
        const id = r.u64();
        if (r.bad) throw new Error("bad SESSION_DEL");
        const s = this.sessions.get(id);
        if (s && s.host === c) this.sessions.delete(id);
        return;
      }
      case T.SessionList: {
        const request = r.u32(), max = r.u32();
        let contexts = null, openOnly = false;
        if (r.left()) {
          const n = r.u8();
          if (n > 16) throw new Error("bad SESSION_LIST");
          contexts = new Map();
          for (let i = 0; i < n; i++) { const id = r.u32(), v = r.u32(); contexts.set(id, v); }
          openOnly = (r.u8() & 1) !== 0;
        }
        if (r.bad || r.left()) throw new Error("bad SESSION_LIST");
        const list = c.b.lists.take(2, 5, now) ? this.listSessions(c, Math.min(max, maxListResults), contexts, openOnly) : [];
        const w = new Writer().u32(request).u32(list.length);
        for (const rec of list) w.blob(rec);
        return this.send(c, T.ListResult, w.bytes());
      }
      case T.SessionGet: {
        const request = r.u32(), id = r.u64();
        if (r.bad) throw new Error("bad SESSION_GET");
        const s = this.sessions.get(id);
        const w = new Writer().u32(request);
        if (s && s.host.proto === c.proto && s.host !== c) w.u8(1).blob(s.record);
        else w.u8(0).blob(new Uint8Array(0));
        return this.send(c, T.GetResult, w.bytes());
      }
      case T.InviteSend: {
        const to = r.u64(), id = r.u64();
        if (r.bad) throw new Error("bad INVITE_SEND");
        if (!c.b.invites.take(10 / 60, 10, now)) return;
        const target = this.players.get(to), s = this.sessions.get(id);
        if (!target || target === c || !s || s.host !== c || target.proto !== c.proto) return;
        let b = this.inviteRate.get(to);
        if (!b) { b = new Bucket(); this.inviteRate.set(to, b); }
        if (!b.take(3 / 60, 3, now)) return; // a target gets at most 3 invites a minute
        return this.send(target, T.Invite, new Writer().u64(c.peer).blob(s.record).bytes());
      }
      case T.PeerCheck: {
        const request = r.u32(), peer = r.u64();
        if (r.bad || r.left()) throw new Error("bad PEER_CHECK");
        let answer = 2;
        if (c.b.peerChecks.take(10, 40, now)) {
          const q = this.players.get(peer);
          answer = q && q !== c && q.proto === c.proto ? 1 : 0;
        }
        return this.send(c, T.PeerResult, new Writer().u32(request).u8(answer).bytes());
      }
      case T.XuidNames: {
        const request = r.u32(), count = r.u8();
        if (count > 16) throw new Error("bad XUID_NAMES");
        for (let i = 0; i < count; i++) r.u64();
        if (r.bad || r.left()) throw new Error("bad XUID_NAMES");
        return this.send(c, T.NamesResult, new Writer().u32(request).u8(0).bytes()); // no statistics kept: no names
      }
      case T.P2PSignal: {
        const to = r.u64(), data = r.blob();
        if (r.bad || r.left() || data.length > maxSignal) throw new Error("bad P2P_SIGNAL");
        if (!c.b.signals.take(10, 30, now)) return;
        const q = this.players.get(to);
        if (!q || q === c || q.proto !== c.proto) return;
        return this.send(q, T.P2PSignalIn, new Writer().u64(c.peer).blob(data).bytes());
      }
      case T.RelaySend: {
        if (!this.relayOn) throw new Error("relay is off");
        const to = r.u64(), data = r.rest();
        if (r.bad || data.length > maxRelayPayload) throw new Error("bad RELAY_SEND");
        if (!c.b.relay.take(400, 800, now) || !c.b.relayBytes.take(256 << 10, 512 << 10, now)) return;
        const q = this.players.get(to);
        if (!q || q === c || q.proto !== c.proto) return;
        return this.send(q, T.RelayData, new Writer().u64(c.peer).raw(data).bytes());
      }
      default:
        throw new Error(`unknown frame type ${type}`);
    }
  }

  // The newest rooms a search asks for, one per host, never the asker's own (as the Go server's listSessions).
  listSessions(c, max, contexts, openOnly) {
    const all = [...this.sessions.values()].filter((s) => s.host.proto === c.proto).sort((a, b) => b.created - a.created);
    const out = [], hosts = new Set();
    let bytes = 0;
    for (const s of all) {
      if (out.length >= max) break;
      if (s.host === c || hosts.has(s.host) || bytes + s.record.length > maxListBytes) continue;
      if (openOnly && !s.info.openPublic) continue;
      if (contexts) {
        let ok = true;
        for (const [id, want] of contexts) if (s.info.contexts.get(id) !== want) { ok = false; break; }
        if (!ok) continue;
      }
      hosts.add(s.host);
      bytes += s.record.length;
      out.push(s.record);
    }
    return out;
  }

  stats() {
    let ranked = 0;
    for (const s of this.sessions.values()) if (s.info.flags & Arbitrated) ranked++;
    return { players: this.players.size, connections: this.conns.size, sessions: this.sessions.size, ranked };
  }
}
