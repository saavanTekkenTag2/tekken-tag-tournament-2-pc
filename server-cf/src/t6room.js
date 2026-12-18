// CATONIX Tekken 6 online lobby (Android port). One Durable Object holds every room, like the TTT2 server's sessions:
//   GET /t6/rooms                                   -> {"rooms":[{"code","name","host","locked","players"}]}
//   WS  /t6/<code>?role=host&name=&player=&pass=    create a room (pass empty = open to anyone)
//   WS  /t6/<code>?role=join&player=&pass=          join it (pass needed only for a locked room)
// Binary messages (controller input, a few bytes a frame) go from one phone to the other unchanged. Text messages
// tell a phone what happens: "role 0" (host, player 1), "role 1" (player 2), "peer <name>", "left",
// and errors before closing: "taken", "noroom", "badpass", "full". A phone may send "ping" text; it is ignored.
import { LiveCore } from "./t6live.js";

const kMaxRooms = 200;
const kHostGraceMs = 20000; // a host who drops can come back to the room this long

export class T6Room {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.rooms = new Map(); // code -> {name, pass, seats:[ws|null, ws|null], names:["",""], hostGone:0}
    this.live = new LiveCore(); // the game's own ONLINE MODE (src/t6live.js)
  }

  async liveFetch(request, url) {
    if (url.pathname === "/t6/net") {
      if (request.headers.get("Upgrade") !== "websocket") return new Response("Tekken 6 relay: connect from the game.", { status: 426 });
      const vip = url.searchParams.get("vip") || "";
      if (!/^f[0-9a-f]{7}$/.test(vip)) return new Response("bad address", { status: 400 });
      const name = (url.searchParams.get("name") || "").slice(0, 20);
      const pair = new WebSocketPair();
      const [client, server] = Object.values(pair);
      server.accept();
      try { server.binaryType = "arraybuffer"; } catch {}
      this.live.open(server, vip, name, (url.searchParams.get("run") || "").slice(0, 32));
      server.addEventListener("message", (e) => {
        // "ping" text: answered with "pong", so the phone can tell a stalled connection (mobile data) from a quiet one
        if (typeof e.data === "string") { if (e.data === "ping") { try { server.send("pong"); } catch {} } return; }
        this.live.relay(vip, new Uint8Array(e.data));
      });
      const gone = () => this.live.close(server, vip);
      server.addEventListener("close", gone);
      server.addEventListener("error", gone);
      return new Response(null, { status: 101, webSocket: client });
    }
    if (url.pathname === "/t6/live/info") return Response.json(this.live.info());
    let body = null;
    if (request.method === "POST") { try { body = await request.json(); } catch { body = null; } }
    const [status, text] = this.live.request(request.method, url.pathname, url.searchParams, body);
    return new Response(text, { status, headers: { "content-type": "text/plain" } });
  }

  list() {
    const now = Date.now();
    const rooms = [];
    for (const [code, r] of this.rooms) {
      if (!r.seats[0] && now - r.hostGone > kHostGraceMs) { this.close(code); continue; }
      rooms.push({ code, name: r.name, host: r.names[0], locked: r.pass !== "",
                   players: (r.seats[0] ? 1 : 0) + (r.seats[1] ? 1 : 0) });
    }
    return rooms;
  }

  close(code) {
    const r = this.rooms.get(code);
    if (!r) return;
    for (const ws of r.seats) if (ws) { try { ws.close(1000, "room closed"); } catch {} }
    this.rooms.delete(code);
  }

  async fetch(request) {
    const url = new URL(request.url);
    if (url.pathname === "/t6/net" || url.pathname.startsWith("/t6/live/")) return this.liveFetch(request, url);
    if (url.pathname === "/t6/rooms") return Response.json({ rooms: this.list() });
    if (request.headers.get("Upgrade") !== "websocket") return new Response("Tekken 6 room: connect from the game.", { status: 426 });
    const code = url.pathname.split("/").pop();
    const q = url.searchParams;
    const host = q.get("role") !== "join";
    const player = (q.get("player") || "PLAYER").slice(0, 20);
    const pass = (q.get("pass") || "").slice(0, 32);
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    server.accept();
    try { server.binaryType = "arraybuffer"; } catch {}
    const refuse = (why) => {
      safeSend(server, why);
      try { server.close(1008, why); } catch {}
      return new Response(null, { status: 101, webSocket: client });
    };

    this.list(); // drops rooms whose host is gone for good
    let r = this.rooms.get(code);
    let slot;
    if (host) {
      if (r && (r.seats[0] || r.pass !== pass)) return refuse("taken");
      if (!r) {
        if (this.rooms.size >= kMaxRooms) return refuse("full");
        r = { name: (q.get("name") || player + "'s room").slice(0, 32), pass, seats: [null, null], names: ["", ""], hostGone: 0 };
        this.rooms.set(code, r);
      }
      slot = 0;
    } else {
      if (!r || (!r.seats[0] && Date.now() - r.hostGone > kHostGraceMs)) return refuse("noroom");
      if (r.pass !== "" && r.pass !== pass) return refuse("badpass");
      if (r.seats[1]) return refuse("full");
      slot = 1;
    }
    r.seats[slot] = server;
    r.names[slot] = player;
    safeSend(server, "role " + slot);
    const other = r.seats[1 - slot];
    if (other) { safeSend(other, "peer " + player); safeSend(server, "peer " + r.names[1 - slot]); }

    server.addEventListener("message", (e) => {
      if (typeof e.data === "string") return; // "ping"
      const to = r.seats[1 - slot];
      if (to) safeSend(to, e.data);
    });
    const gone = () => {
      if (r.seats[slot] !== server) return;
      r.seats[slot] = null;
      if (slot === 0) r.hostGone = Date.now();
      const to = r.seats[1 - slot];
      if (to) safeSend(to, "left");
      if (!r.seats[0] && !r.seats[1]) this.rooms.delete(code);
    };
    server.addEventListener("close", gone);
    server.addEventListener("error", gone);
    return new Response(null, { status: 101, webSocket: client });
  }
}

function safeSend(ws, data) {
  try { ws.send(data); } catch {}
}
