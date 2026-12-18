// CATONIX Tekken 6 netplay room relay (Android port, PLAY ONLINE). One Durable Object per room code: two phones
// connect to wss://<host>/t6/<code>?role=host|join; every binary message from one is sent to the other unchanged
// (controller input, a few bytes a frame). Text messages tell the phones what happens in the room:
// "role 0" (you host, player 1), "role 1" (you joined, player 2), "peer" (the other player is in), "left", "full".
export class T6Room {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.slots = [null, null]; // 0 host, 1 guest
  }

  async fetch(request) {
    if (request.headers.get("Upgrade") !== "websocket") return new Response("Tekken 6 room: connect from the game.", { status: 426 });
    const url = new URL(request.url);
    const want = url.searchParams.get("role") === "join" ? 1 : 0;
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    server.accept();
    try { server.binaryType = "arraybuffer"; } catch {}
    // the wanted seat, or the other one if it is free (a host who reconnects, two "joins")
    let slot = this.slots[want] ? (this.slots[1 - want] ? -1 : 1 - want) : want;
    if (slot < 0) {
      server.send("full");
      server.close(1008, "room full");
      return new Response(null, { status: 101, webSocket: client });
    }
    this.slots[slot] = server;
    server.send("role " + slot);
    const other = this.slots[1 - slot];
    if (other) { safeSend(other, "peer"); safeSend(server, "peer"); }
    server.addEventListener("message", (e) => {
      if (typeof e.data === "string") return;
      const to = this.slots[1 - slot];
      if (to) safeSend(to, e.data);
    });
    const gone = () => {
      if (this.slots[slot] !== server) return;
      this.slots[slot] = null;
      const to = this.slots[1 - slot];
      if (to) safeSend(to, "left");
    };
    server.addEventListener("close", gone);
    server.addEventListener("error", gone);
    return new Response(null, { status: 101, webSocket: client });
  }
}

function safeSend(ws, data) {
  try { ws.send(data); } catch {}
}
