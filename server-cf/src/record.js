// A session record (SES2), checked as server/internal/record does: the server lists only what a host may publish.
import { Reader } from "./wire.js";

export const Magic = 0x32534553; // "SES2"
export const MaxSize = 16 << 10;
const MaxEntries = 64, MaxValue = 4096, MaxSlots = 32;
const infoSize = 0x3c;
const infoHostOff = 8 + 0x18; // XNKID, then XNADDR.abOnline = the host's peer id (big-endian)
export const Arbitrated = 0x10;

function be64(b, at) { return new DataView(b.buffer, b.byteOffset + at, 8).getBigUint64(0, false); }

// Returns { id, host, hostXUID, flags, filled, max, openPublic, contexts } or throws.
export function checkRecord(rec, sender) {
  if (rec.length > MaxSize) throw new Error(`record: ${rec.length} bytes`);
  const r = new Reader(rec);
  const magic = r.u32(), id = r.u64(), host = r.u64();
  const hostXUID = r.u64(), flags = r.u32();
  const maxPublic = r.u32(), maxPrivate = r.u32(), filledPublic = r.u32(), filledPrivate = r.u32();
  const info = r.bytes(infoSize);
  const nCtx = r.u32();
  if (r.bad || magic !== Magic || nCtx > MaxEntries) throw new Error("record: malformed");
  const contexts = new Map();
  for (let i = 0; i < nCtx; i++) {
    const cid = r.u32(), value = r.u32();
    contexts.set(cid, value);
  }
  const nProp = r.u32();
  if (r.bad || nProp > MaxEntries) throw new Error("record: malformed");
  for (let i = 0; i < nProp; i++) {
    r.u32();
    const size = r.u32();
    if (r.bad || size > MaxValue) throw new Error("record: malformed");
    r.bytes(size);
  }
  if (r.bad) throw new Error("record: malformed");
  const left = r.left();
  if (left !== 0 && left !== 4) throw new Error("record: malformed"); // the optional netcode word
  if (id === 0n) throw new Error("record: no session id");
  if (host !== sender) throw new Error("record: host is not the sender");
  if (be64(info, 0) !== id) throw new Error("record: session info is for another session");
  if (be64(info, infoHostOff) !== sender) throw new Error("record: session info names another host");
  if (maxPublic > MaxSlots || maxPrivate > MaxSlots || filledPublic > maxPublic || filledPrivate > maxPrivate)
    throw new Error("record: bad slot counts");
  return {
    id, host, hostXUID, flags, filled: filledPublic + filledPrivate, max: maxPublic + maxPrivate,
    openPublic: filledPublic < maxPublic, contexts,
  };
}
