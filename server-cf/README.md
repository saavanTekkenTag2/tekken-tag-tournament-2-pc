# TTT2 online server on Cloudflare (Free plan)

Where the Android game finds other players, at no cost: one Cloudflare Worker with one Durable Object. It speaks the
community server's protocol (`server/PROTOCOL.md`, version 2) over a secure WebSocket, so the game's online code is the
same as for the Go server (`server/`); only the connection under it differs.

| | Go server (`server/`) | This server |
|---|---|---|
| Runs on | any Linux VPS (paid) | Cloudflare Workers Free plan |
| Connection | TLS on TCP 28200, key pinned on first use | `wss://<host>/ws` (Cloudflare's certificate) |
| Matches | Steam P2P, or the UDP relay (`relay_port`) | phone to phone (P2P_SIGNAL), else relayed over the WebSocket |
| Statistics, ranks, GIN | yes | not yet |

## Protocol additions

* **Byte stream in WebSocket messages.** The game's frames (`u32 size, u8 type, payload`) are one byte stream, cut into
  binary WebSocket messages anywhere; the server sends one frame per message.
* **Identity.** The certificate is Cloudflare's and changes, so a game's identity of the server (what device logins and
  Steam tickets are made for) comes from the host name: `fingerprint = SHA-256("ttt2-wss:" + host in lower case)`,
  `identity = "ttt2-" + base64url of its first 19 bytes`. Device logins are those of `PROTOCOL.md` ("Device logins").
* **WELCOME flag bit 7** (128): this connection carries P2P_SIGNAL and RELAY_SEND.
* **Frames:**

| Type | Name | Direction | Payload |
|---|---|---|---|
| 21 | P2P_SIGNAL | C->S | u64 to, blob (at most 2048 bytes): a direct-connection attempt, passed on untouched |
| 22 | RELAY_SEND | C->S | u64 to, payload (at most 1200 bytes, the rest of the frame): a match packet |
| 116 | P2P_SIGNAL_IN | S->C | u64 from, blob |
| 117 | RELAY_DATA | S->C | u64 from, payload |

  Both go only to an online player of the same game version (not the sender). Limits per player: signals 10 a second
  (burst 30), relayed packets 400 a second / 256 KiB a second (bursts twice that).
* **GET /info**: name, region, players online, rooms (JSON) - for the server list (no UDP on Cloudflare).
* Steam players (PC) are refused unless `TRUST_STEAM_IDS = "true"` (their IDs are not checked here).

## Free plan budget

Incoming WebSocket messages count 20 to a request; outgoing ones are free. 100,000 requests a day are about 2 million
messages: a player online all day pings 17,280 times (864 requests); a relayed match at 60 packets a second each way
uses about 21,600 requests an hour. One always-on Durable Object uses about 10,800 of the 13,000 GB-s a day. Over a
limit, Cloudflare refuses further work until 00:00 UTC (05:30 in India) - nothing is ever charged on the Free plan.

## Deploy (GitHub Actions)

1. Cloudflare dashboard: **My Profile > API Tokens > Create Token > "Edit Cloudflare Workers"** template > Create; copy it.
2. `gh secret set CLOUDFLARE_API_TOKEN -R saavanTekkenTag2/tekken-tag-tournament-2-pc` and paste it.
3. `gh workflow run cloudflare.yml -R saavanTekkenTag2/tekken-tag-tournament-2-pc --ref android` (pushes to
   `server-cf/` deploy by themselves). The run's summary shows the address (`https://ttt2-online.<name>.workers.dev`);
   `/info` on it answers when it is up. The first deploy may ask (in the log) to pick a workers.dev subdomain in the
   dashboard once (Workers & Pages).

## Test

`node --test test/*.test.mjs` (logins, refusals, rooms, invites, peer checks, signals, relay, limits, timeouts).
Locally in Cloudflare's runtime: `npx wrangler dev` and connect to `ws://127.0.0.1:8787/ws`.
