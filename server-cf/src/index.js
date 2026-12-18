// TTT2 online server on Cloudflare Workers (Free plan): the game connects to wss://<host>/ws; everything lives in one
// Durable Object (src/hub.js). GET /info answers the server list (JSON) - Cloudflare has no UDP for the Go server's
// status query.
import { HubCore } from "./hub.js";
export { T6Room } from "./t6room.js";

export class Hub {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.core = new HubCore(env, () => Date.now(), (s) => console.log(s));
    this.timer = null;
  }

  async fetch(request) {
    const url = new URL(request.url);
    if (url.pathname === "/info") {
      const s = this.core.stats();
      return Response.json({
        name: this.core.env.NAME || "CATONIX Online", region: this.core.env.REGION || "asia",
        motd: this.core.env.MOTD || "Welcome!", protocols: this.core.protocols,
        players: s.players, maxPlayers: this.core.maxPlayers, sessions: s.sessions,
      });
    }
    if (request.headers.get("Upgrade") !== "websocket") return new Response("TTT2 online server: connect from the game.", { status: 426 });
    await this.core.setHost(url.hostname);
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    server.accept();
    // Binary messages as ArrayBuffers (newer compatibility dates deliver Blobs by default, as the web standard does).
    try { server.binaryType = "arraybuffer"; } catch {}
    const c = this.core.open(server);
    let pending = Promise.resolve(); // Blob reads are asynchronous: keep the byte stream in order
    server.addEventListener("message", (e) => {
      if (typeof e.data === "string") return this.core.close(c, 1003, "binary only");
      if (e.data instanceof ArrayBuffer) {
        pending = pending.then(() => this.core.message(c, new Uint8Array(e.data)));
      } else {
        const blob = e.data.arrayBuffer();
        pending = pending.then(async () => this.core.message(c, new Uint8Array(await blob)));
      }
    });
    server.addEventListener("close", () => this.core.close(c));
    server.addEventListener("error", () => this.core.close(c));
    if (!this.timer) this.timer = setInterval(() => this.core.sweep(), 10_000);
    return new Response(null, { status: 101, webSocket: client });
  }
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    // Tekken 6 Android online lobby: /t6/rooms (list) and /t6/<room code> (play); every room in one object
    // (src/t6room.js)
    // and the game's own ONLINE MODE: /t6/net (relay) and /t6/live/... (sessions), src/t6live.js
    if ((url.pathname === "/t6/rooms" || /^\/t6\/[0-9]{4,8}$/.test(url.pathname) || url.pathname === "/t6/net" ||
         url.pathname.startsWith("/t6/live/")) && env.T6ROOM)
      return env.T6ROOM.get(env.T6ROOM.idFromName("t6lobby")).fetch(request);
    if (url.pathname !== "/ws" && url.pathname !== "/info") return new Response("Not found", { status: 404 });
    const hub = env.HUB.get(env.HUB.idFromName("hub"));
    return hub.fetch(request);
  },
};
