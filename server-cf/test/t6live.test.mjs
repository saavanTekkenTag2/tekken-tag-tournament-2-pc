// Tekken 6 online services (src/t6live.js): sessions and the relay, in the formats native/android/live.cpp uses.
import test from "node:test";
import assert from "node:assert/strict";
import { LiveCore } from "../src/t6live.js";

class FakeWs {
  constructor() { this.got = []; }
  send(d) { this.got.push(d); }
  close() { this.closed = true; }
}

const host = "f0a1b2c3", guest = "f0d4e5f6";
const q = (s) => new URLSearchParams(s);

test("a hosted session is found by another phone, joined, and hidden when full", () => {
  const live = new LiveCore();
  const a = new FakeWs(), b = new FakeWs();
  live.open(a, host, "SAVAN");
  live.open(b, guest, "NECRO");
  const [st] = live.request("POST", "/t6/live/create", null, {
    id: "80112233445566aa", vip: host, key: "00112233445566778899aabbccddeeff", name: "SAVAN",
    flags: 0x2f, pub: 2, priv: 0, ctx: { "32778": 1 }, props: { "268435475": "00000003" } });
  assert.equal(st, 200);
  assert.equal(live.request("GET", "/t6/live/search", q("vip=" + host), null)[1], "", "own session not listed");
  const [, found] = live.request("GET", "/t6/live/search", q("vip=" + guest), null);
  assert.match(found, /^S 80112233445566aa f0a1b2c3 00112233445566778899aabbccddeeff 2 0 1 0 SAVAN$/m);
  assert.match(found, /^C 32778 1$/m);
  assert.match(found, /^P 268435475 00000003$/m);
  assert.equal(live.request("GET", "/t6/live/get", q("id=80112233445566aa"), null)[1], host);
  live.request("POST", "/t6/live/join", null, { id: "80112233445566aa", n: 1 });
  assert.equal(live.request("GET", "/t6/live/search", q("vip=" + guest), null)[1], "", "full session hidden");
  live.close(a, host);
  assert.equal(live.request("GET", "/t6/live/get", q("id=80112233445566aa"), null)[0], 200, "kept while it may come back");
});

test("a session needs its host's relay connection", () => {
  const live = new LiveCore();
  const [st] = live.request("POST", "/t6/live/create", null, {
    id: "8000000000000001", vip: host, key: "0".repeat(32), pub: 2 });
  assert.equal(st, 409);
});

test("datagrams reach the other phone with the sender's address and ports", () => {
  const live = new LiveCore();
  const a = new FakeWs(), b = new FakeWs();
  live.open(a, host, "A");
  live.open(b, guest, "B");
  // two datagrams in one message from the host: to guest port 1000 (0x03E8) from port 1000, payloads 3 and 2 bytes
  const dst = [0xf0, 0xd4, 0xe5, 0xf6];
  const msg = new Uint8Array([0, 11, ...dst, 0x03, 0xe8, 0x03, 0xe8, 1, 2, 3, 0, 10, ...dst, 0x03, 0xe8, 0x03, 0xe8, 9, 9]);
  live.relay(host, msg);
  assert.equal(b.got.length, 1, "one message for both");
  const got = b.got[0];
  assert.deepEqual([...got.subarray(0, 13)], [0, 11, 0xf0, 0xa1, 0xb2, 0xc3, 0x03, 0xe8, 0x03, 0xe8, 1, 2, 3]);
  assert.deepEqual([...got.subarray(13)], [0, 10, 0xf0, 0xa1, 0xb2, 0xc3, 0x03, 0xe8, 0x03, 0xe8, 9, 9]);
  assert.equal(a.got.length, 0);
  live.relay(host, new Uint8Array([0, 11, 0xf0, 1, 2, 3, 0, 1, 0, 1, 7, 7, 7])); // nobody there: dropped
  assert.equal(b.got.length, 1);
});

test("a new launch of the host's app drops its old sessions, a reconnect keeps them", () => {
  const live = new LiveCore();
  const a = new FakeWs(), b = new FakeWs();
  live.open(a, host, "A", "run1");
  live.open(b, guest, "B", "g");
  live.request("POST", "/t6/live/create", null, { id: "8000000000000001", vip: host, key: "0".repeat(32), pub: 2 });
  live.open(new FakeWs(), host, "A", "run1");
  assert.match(live.request("GET", "/t6/live/search", q("vip=" + guest), null)[1], /^S 8000000000000001/);
  live.open(new FakeWs(), host, "A", "run2");
  assert.equal(live.request("GET", "/t6/live/search", q("vip=" + guest), null)[1], "");
});

test("a phone that drops and comes back gets what arrived meanwhile; one that stays away loses its sessions", () => {
  let t = 0;
  const live = new LiveCore(() => t);
  const a = new FakeWs(), b = new FakeWs();
  live.open(a, host, "A", "r");
  live.open(b, guest, "B", "g");
  live.request("POST", "/t6/live/create", null, { id: "8000000000000002", vip: host, key: "0".repeat(32), pub: 2 });
  live.close(a, host);
  t = 2000;
  live.relay(guest, new Uint8Array([0, 9, 0xf0, 0xa1, 0xb2, 0xc3, 0x03, 0xe8, 0, 0, 5]));
  const a2 = new FakeWs();
  live.open(a2, host, "A", "r");
  assert.equal(a2.got.length, 1, "held datagram delivered on reconnect");
  assert.match(live.request("GET", "/t6/live/search", q("vip=" + guest), null)[1], /^S 8000000000000002/);
  live.close(a2, host);
  t = 20000;
  assert.equal(live.request("GET", "/t6/live/search", q("vip=" + guest), null)[1], "", "gone after the hold");
});
