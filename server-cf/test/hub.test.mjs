// node --test test/  (Node 20+: WebCrypto is global)
import { test } from "node:test";
import assert from "node:assert/strict";
import { HubCore, FlagChecked, FlagWsRelay, cleanName } from "../src/hub.js";
import { T, Err, Writer, Reader, ProtocolVersion } from "../src/wire.js";
import { deviceId, message, b64urlEncode, identityFor, Prefix } from "../src/devauth.js";
import { Magic, Arbitrated } from "../src/record.js";

const PROTO = "ttt2-port-13-rollback";
const HOST = "online.catonix.in";

class FakeWs {
  constructor() { this.out = []; this.closed = null; this.at = 0; }
  send(bytes) { this.out.push(bytes); }
  close(code, reason) { this.closed = { code, reason }; }
  // frames sent since the last call: [type, Reader]
  frames() {
    const got = [];
    for (; this.at < this.out.length; this.at++) {
      const f = this.out[this.at];
      got.push([f[4], new Reader(f.subarray(5))]);
    }
    return got;
  }
}

function frame(type, payload) {
  const out = new Uint8Array(5 + payload.length);
  new DataView(out.buffer).setUint32(0, 1 + payload.length, true);
  out[4] = type;
  out.set(payload, 5);
  return out;
}

async function newPhone() {
  const kp = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const pub = new Uint8Array(await crypto.subtle.exportKey("raw", kp.publicKey));
  return { kp, pub, id: await deviceId(pub) };
}

async function ticket(phone, identity, { unix = Math.floor(Date.now() / 1000), nonce, id = phone.id } = {}) {
  const n = b64urlEncode(nonce || crypto.getRandomValues(new Uint8Array(16)));
  const sig = new Uint8Array(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, phone.kp.privateKey, message(identity, id, unix, n)));
  return new TextEncoder().encode(`${Prefix}${b64urlEncode(phone.pub)}:${unix}:${n}:${b64urlEncode(sig)}`);
}

async function hub(env = {}) {
  const h = new HubCore(env);
  await h.setHost(HOST);
  return h;
}

// Connects and logs in; returns { c, ws, welcome: [type, Reader] }.
async function login(h, peer, tk, { proto = PROTO, name = "Player", chunked = false } = {}) {
  const ws = new FakeWs();
  const c = h.open(ws);
  const bytes = [
    ...frame(T.Hello, new Writer().u16(ProtocolVersion).str(proto).str("test").bytes()),
    ...frame(T.Auth, new Writer().u64(peer).str(name).blob(tk).str("").bytes()),
  ];
  if (chunked) for (const b of bytes) await h.message(c, Uint8Array.of(b));
  else await h.message(c, Uint8Array.from(bytes));
  const fs = ws.frames();
  return { c, ws, welcome: fs[0] };
}

async function phoneIn(h, opts = {}) {
  const p = await newPhone();
  const s = await login(h, p.id, await ticket(p, h.identity, { unix: Math.floor(h.now() / 1000) }), opts);
  assert.equal(s.welcome[0], T.Welcome, "WELCOME expected");
  return { ...s, phone: p, peer: p.id };
}

function record(id, host, { maxPublic = 2, filledPublic = 1, contexts = [], flags = 0 } = {}) {
  const info = new Uint8Array(0x3c);
  const dv = new DataView(info.buffer);
  dv.setBigUint64(0, id, false);
  dv.setBigUint64(0x20, host, false);
  const w = new Writer().u32(Magic).u64(id).u64(host).u64(0x0009000012345678n).u32(flags)
    .u32(maxPublic).u32(0).u32(filledPublic).u32(0).raw(info).u32(contexts.length);
  for (const [k, v] of contexts) w.u32(k).u32(v);
  w.u32(0);
  return w.bytes();
}

async function send(h, s, type, w) { await h.message(s.c, frame(type, w.bytes())); }

test("identity is the same on both sides and pinned to the host name", async () => {
  const a = await identityFor("online.catonix.in"), b = await identityFor("ONLINE.catonix.in");
  assert.equal(a, b);
  assert.equal(a.length, 31);
  assert.ok(a.startsWith("ttt2-"));
  assert.notEqual(a, await identityFor("other.example"));
});

test("a phone logs in: WELCOME with its id, checked, relay on", async () => {
  const h = await hub();
  const s = await phoneIn(h, { name: "Savan!! the  Best" });
  const r = s.welcome[1];
  assert.equal(r.u64(), s.peer);
  assert.equal(r.u8(), FlagChecked | FlagWsRelay);
  assert.equal(r.str(), "CATONIX Online");
  assert.equal(h.players.get(s.peer).name, "Savan the Best");
});

test("the login also works one byte per message (a byte stream)", async () => {
  const h = await hub();
  const p = await newPhone();
  const s = await login(h, p.id, await ticket(p, h.identity), { chunked: true });
  assert.equal(s.welcome[0], T.Welcome);
});

test("refusals", async () => {
  const h = await hub();
  const expect = async (name, peer, tk, code, opts) => {
    const s = await login(h, peer, tk, opts);
    assert.equal(s.welcome[0], T.Error, name);
    assert.equal(s.welcome[1].u32(), code, name);
    assert.ok(s.ws.closed, `${name}: closed`);
  };
  const p = await newPhone(), q = await newPhone();
  await expect("Steam login while Steam is off", 0x0110000100000001n, new Uint8Array(0), Err.Auth);
  await expect("device id without a key", p.id, new Uint8Array(0), Err.Auth);
  await expect("login made for another server", p.id, await ticket(p, await identityFor("evil.example")), Err.Auth);
  await expect("someone else's id", p.id, await ticket(q, h.identity, { id: p.id }), Err.Auth);
  await expect("clock far off", p.id, await ticket(p, h.identity, { unix: Math.floor(Date.now() / 1000) - 3600 }), Err.Auth);
  await expect("another game version", p.id, await ticket(p, h.identity), Err.GameVersion, { proto: "ttt2-port-1" });
  const tk = await ticket(p, h.identity);
  assert.equal((await login(h, p.id, tk)).welcome[0], T.Welcome);
  await expect("the same login replayed", p.id, tk, Err.Auth);
  assert.equal(h.players.size, 1);
});

test("Steam IDs are let in only when trusted", async () => {
  const h = await hub({ TRUST_STEAM_IDS: "true" });
  const s = await login(h, 0x0110000100000007n, new Uint8Array(0));
  assert.equal(s.welcome[0], T.Welcome);
  s.welcome[1].u64();
  assert.equal(s.welcome[1].u8() & FlagChecked, 0);
  const dup = await login(h, 0x0110000100000007n, new Uint8Array(0));
  assert.equal(dup.welcome[0], T.Error, "an unchecked id cannot replace one online");
});

test("a phone reconnecting replaces its old connection", async () => {
  const h = await hub();
  const a = await phoneIn(h);
  await send(h, a, T.SessionPut, new Writer().blob(record(0x77n, a.peer)));
  const b = await login(h, a.peer, await ticket(a.phone, h.identity));
  assert.equal(b.welcome[0], T.Welcome);
  assert.ok(a.ws.closed);
  assert.equal(h.players.get(a.peer), b.c);
  assert.equal(h.sessions.size, 0, "the old connection's rooms went with it");
});

test("rooms: put, list (newest first, one per host, never your own), get, delete, filters", async () => {
  let t = 1_000_000;
  const h = new HubCore({}, () => t);
  await h.setHost(HOST);
  const a = await phoneIn(h), b = await phoneIn(h), c = await phoneIn(h);
  await send(h, a, T.SessionPut, new Writer().blob(record(1n, a.peer, { contexts: [[3, 1]] })));
  t += 10;
  await send(h, a, T.SessionPut, new Writer().blob(record(2n, a.peer, { contexts: [[3, 2]] })));
  t += 10;
  await send(h, b, T.SessionPut, new Writer().blob(record(3n, b.peer, { filledPublic: 2 })));
  t += 1000;
  const list = async (who, filters) => {
    const w = new Writer().u32(9).u32(64);
    if (filters) {
      w.u8(filters.ctx.length);
      for (const [k, v] of filters.ctx) w.u32(k).u32(v);
      w.u8(filters.open ? 1 : 0);
    }
    await send(h, who, T.SessionList, w);
    const [type, r] = who.ws.frames().pop();
    assert.equal(type, T.ListResult);
    assert.equal(r.u32(), 9);
    const n = r.u32(), ids = [];
    for (let i = 0; i < n; i++) { const b = r.blob(); ids.push(new DataView(b.buffer, b.byteOffset, b.length).getBigUint64(4, true)); }
    return ids;
  };
  assert.deepEqual(await list(c), [3n, 2n], "newest first, one room per host");
  assert.deepEqual(await list(a), [3n], "never your own");
  t += 1000;
  assert.deepEqual(await list(c, { ctx: [[3, 1]], open: false }), [1n], "context filter");
  t += 1000;
  assert.deepEqual(await list(c, { ctx: [], open: true }), [2n], "open only: the full room is left out");

  await send(h, c, T.SessionGet, new Writer().u32(5).u64(3n));
  let [type, r] = c.ws.frames().pop();
  assert.equal(type, T.GetResult);
  assert.equal(r.u32(), 5);
  assert.equal(r.u8(), 1);

  await send(h, b, T.SessionDel, new Writer().u64(3n));
  await send(h, c, T.SessionGet, new Writer().u32(6).u64(3n));
  [type, r] = c.ws.frames().pop();
  r.u32();
  assert.equal(r.u8(), 0, "deleted");

  // a record naming another host closes the connection
  await send(h, c, T.SessionPut, new Writer().blob(record(9n, a.peer)));
  assert.ok(c.ws.closed);
  // someone else's session id
  await send(h, b, T.SessionPut, new Writer().blob(record(1n, b.peer)));
  assert.ok(b.ws.closed, "taking another host's room id");
});

test("at most 4 rooms each", async () => {
  let t = 0;
  const h = new HubCore({}, () => (t += 1000));
  await h.setHost(HOST);
  const a = await phoneIn(h);
  for (let i = 1n; i <= 4n; i++) await send(h, a, T.SessionPut, new Writer().blob(record(i, a.peer)));
  assert.equal(h.sessions.size, 4);
  await send(h, a, T.SessionPut, new Writer().blob(record(5n, a.peer)));
  assert.ok(a.ws.closed);
});

test("invites reach the target, from rooms of your own only, 3 a minute per target", async () => {
  let t = 0;
  const h = new HubCore({}, () => (t += 100));
  await h.setHost(HOST);
  const a = await phoneIn(h), b = await phoneIn(h);
  await send(h, a, T.SessionPut, new Writer().blob(record(1n, a.peer)));
  for (let i = 0; i < 5; i++) await send(h, a, T.InviteSend, new Writer().u64(b.peer).u64(1n));
  const got = b.ws.frames().filter(([type]) => type === T.Invite);
  assert.equal(got.length, 3);
  assert.equal(got[0][1].u64(), a.peer);
  await send(h, b, T.InviteSend, new Writer().u64(a.peer).u64(1n)); // not b's room
  assert.equal(a.ws.frames().filter(([type]) => type === T.Invite).length, 0);
});

test("peer checks", async () => {
  const h = await hub();
  const a = await phoneIn(h), b = await phoneIn(h);
  const ask = async (peer) => {
    await send(h, a, T.PeerCheck, new Writer().u32(1).u64(peer));
    const [type, r] = a.ws.frames().pop();
    assert.equal(type, T.PeerResult);
    r.u32();
    return r.u8();
  };
  assert.equal(await ask(b.peer), 1);
  assert.equal(await ask(a.peer), 0, "not yourself");
  assert.equal(await ask(0x1234n), 0);
});

test("signals and relayed packets reach the other player, marked as the sender's", async () => {
  const h = await hub();
  const a = await phoneIn(h), b = await phoneIn(h);
  await send(h, a, T.P2PSignal, new Writer().u64(b.peer).blob(Uint8Array.of(1, 2, 3)));
  let [type, r] = b.ws.frames().pop();
  assert.equal(type, T.P2PSignalIn);
  assert.equal(r.u64(), a.peer);
  assert.deepEqual([...r.blob()], [1, 2, 3]);

  await send(h, b, T.RelaySend, new Writer().u64(a.peer).raw(Uint8Array.of(9, 8, 7)));
  [type, r] = a.ws.frames().pop();
  assert.equal(type, T.RelayData);
  assert.equal(r.u64(), b.peer);
  assert.deepEqual([...r.rest()], [9, 8, 7]);

  await send(h, b, T.RelaySend, new Writer().u64(0x999n).raw(Uint8Array.of(1)));
  assert.equal(a.ws.frames().length, 0, "to nobody: dropped");
  await send(h, b, T.RelaySend, new Writer().u64(a.peer).raw(new Uint8Array(1201)));
  assert.ok(b.ws.closed, "oversized relay packet");
});

test("relay rate limit", async () => {
  const h = new HubCore({}, () => 5000);
  await h.setHost(HOST);
  const a = await phoneIn(h), b = await phoneIn(h);
  for (let i = 0; i < 1000; i++) await send(h, a, T.RelaySend, new Writer().u64(b.peer).raw(Uint8Array.of(i & 255)));
  assert.equal(b.ws.frames().length, 800, "the burst, then dropped");
});

test("pings, idle and login timeouts", async () => {
  let t = 0;
  const h = new HubCore({}, () => t);
  await h.setHost(HOST);
  const a = await phoneIn(h);
  await send(h, a, T.Ping, new Writer().u64(42n));
  const [type, r] = a.ws.frames().pop();
  assert.equal(type, T.Pong);
  assert.equal(r.u64(), 42n);
  const lurker = new FakeWs();
  h.open(lurker);
  t = 11_000;
  h.sweep();
  assert.ok(lurker.closed, "no login within 10 s");
  assert.ok(!a.ws.closed);
  t = 31_000;
  h.sweep();
  assert.ok(a.ws.closed, "no ping for 30 s");
  assert.equal(h.players.size, 0);
});

test("oversized and unknown frames close the connection", async () => {
  const h = await hub();
  const ws = new FakeWs();
  const c = h.open(ws);
  const big = new Uint8Array(8);
  new DataView(big.buffer).setUint32(0, 17 << 10, true);
  await h.message(c, big);
  assert.ok(ws.closed, "frame over 16 KiB before login");
  const a = await phoneIn(h);
  await send(h, a, 99, new Writer());
  assert.ok(a.ws.closed);
});

test("names are cleaned as the Go server cleans them", () => {
  assert.equal(cleanName("  King  of  Iron  "), "King of Iron");
  assert.equal(cleanName("!!!"), "PLAYER");
  assert.equal(cleanName("abcdefghijklmnopqrstuvwxyz"), "abcdefghijklmno");
});
