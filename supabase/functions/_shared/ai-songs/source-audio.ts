// Inspection of an uploaded source file at `submit` (docs/ai-songs.md 3.2, 8.5). The server never
// transcodes; it only reads headers and tables. Anything unknown, damaged or disagreeing is invalid.

export type WavInfo = {
  formatTag: number;
  pcm16: boolean;
  channels: number;
  sampleRate: number;
  bitsPerSample: number;
  byteRate: number;
  blockAlign: number;
  seconds: number;
};

export type M4aInfo = { channels: number; sampleRate: number; seconds: number; aac: boolean };

export type Inspection = { valid: true; seconds: number } | { valid: false; reason: string };

const fourcc = (bytes: Uint8Array, offset: number) =>
  offset + 4 <= bytes.length ? String.fromCharCode(bytes[offset], bytes[offset + 1], bytes[offset + 2], bytes[offset + 3]) : "";

const view = (bytes: Uint8Array) => new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);

// KSDATAFORMAT_SUBTYPE_PCM, as WAVE_FORMAT_EXTENSIBLE files carry it after the cbSize field.
const PCM_SUBTYPE = [0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10, 0x00, 0x80, 0x00, 0x00, 0xaa, 0x00, 0x38, 0x9b, 0x71];

/**
 * Walks the RIFF chunks (a filler chunk may come before `data`), reads `fmt ` and the length of
 * `data`. A `data` length of 0 or 0xFFFFFFFF (a writer that never finalised it) means "to the end
 * of the file". Returns null for anything that is not a readable WAVE file.
 */
export function readWav(bytes: Uint8Array): WavInfo | null {
  if (bytes.length < 12 || fourcc(bytes, 0) !== "RIFF" || fourcc(bytes, 8) !== "WAVE") return null;
  const dv = view(bytes);
  let offset = 12;
  let fmt: Omit<WavInfo, "seconds"> | null = null;
  while (offset + 8 <= bytes.length) {
    const id = fourcc(bytes, offset);
    const size = dv.getUint32(offset + 4, true);
    const body = offset + 8;
    if (id === "fmt ") {
      if (size < 16 || body + size > bytes.length) return null;
      const formatTag = dv.getUint16(body, true);
      const channels = dv.getUint16(body + 2, true);
      const sampleRate = dv.getUint32(body + 4, true);
      const byteRate = dv.getUint32(body + 8, true);
      const blockAlign = dv.getUint16(body + 12, true);
      const bitsPerSample = dv.getUint16(body + 14, true);
      let pcm = formatTag === 1;
      if (formatTag === 0xfffe) {
        // WAVE_FORMAT_EXTENSIBLE: cbSize (2), valid bits (2), channel mask (4), sub-format GUID (16).
        if (size < 40) return null;
        pcm = PCM_SUBTYPE.every((b, i) => bytes[body + 24 + i] === b);
      }
      fmt = { formatTag, pcm16: pcm && bitsPerSample === 16, channels, sampleRate, bitsPerSample, byteRate, blockAlign };
    } else if (id === "data") {
      if (!fmt || fmt.byteRate === 0 || fmt.blockAlign === 0) return null;
      const remaining = bytes.length - body;
      const length = size === 0 || size === 0xffffffff ? remaining : size;
      if (length > remaining || length === 0) return null;
      return { ...fmt, seconds: length / fmt.byteRate };
    }
    if (size > bytes.length - body) return null; // a chunk that runs past the end: truncated
    offset = body + size + (size % 2); // chunks are padded to an even length
  }
  return null;
}

/** The rules of 3.2 for a WAV source: PCM 16-bit, 1 or 2 channels, 44.1 or 48 kHz. */
export function inspectWav(bytes: Uint8Array): Inspection {
  const info = readWav(bytes);
  if (!info) return { valid: false, reason: "not_wav" };
  if (!info.pcm16) return { valid: false, reason: "not_pcm16" };
  if (info.channels < 1 || info.channels > 2) return { valid: false, reason: "channels" };
  if (info.sampleRate !== 44_100 && info.sampleRate !== 48_000) return { valid: false, reason: "sample_rate" };
  // The header's own arithmetic must agree, or the length computed from it means nothing.
  const blockAlign = info.channels * 2;
  if (info.blockAlign !== blockAlign || info.byteRate !== info.sampleRate * blockAlign) {
    return { valid: false, reason: "header" };
  }
  return { valid: true, seconds: info.seconds };
}

// ------------------------------------------------------------------ MPEG-4 audio

type Box = { type: string; start: number; body: number; end: number };

/** The boxes inside [from, to). Null when a box size is impossible (damaged or truncated). */
function boxes(bytes: Uint8Array, from: number, to: number): Box[] | null {
  const dv = view(bytes);
  const out: Box[] = [];
  let offset = from;
  while (offset < to) {
    if (offset + 8 > to) return null;
    let size = dv.getUint32(offset);
    const type = fourcc(bytes, offset + 4);
    let body = offset + 8;
    if (size === 1) {
      if (offset + 16 > to) return null;
      const big = dv.getBigUint64(offset + 8);
      if (big > BigInt(Number.MAX_SAFE_INTEGER)) return null;
      size = Number(big);
      body = offset + 16;
    } else if (size === 0) {
      size = to - offset;
    }
    if (size < body - offset || offset + size > to) return null;
    out.push({ type, start: offset, body, end: offset + size });
    offset += size;
  }
  return out;
}

const child = (list: Box[] | null, type: string) => list?.find((b) => b.type === type) ?? null;

/** Reads an MPEG-4 descriptor length (1 to 4 bytes, 7 bits each). */
function descriptorLength(bytes: Uint8Array, offset: number, end: number): { length: number; next: number } | null {
  let length = 0;
  for (let i = 0; i < 4; i++) {
    if (offset >= end) return null;
    const b = bytes[offset++];
    length = (length << 7) | (b & 0x7f);
    if ((b & 0x80) === 0) return { length, next: offset };
  }
  return null;
}

/** The objectTypeIndication of the decoder config in an `esds` box (0x40 = MPEG-4 audio). */
function esdsObjectType(bytes: Uint8Array, box: Box): number | null {
  let p = box.body + 4; // version and flags
  if (p >= box.end || bytes[p] !== 0x03) return null; // ES_Descriptor
  const es = descriptorLength(bytes, p + 1, box.end);
  if (!es) return null;
  p = es.next + 2; // ES_ID
  if (p >= box.end) return null;
  const flags = bytes[p++];
  if (flags & 0x80) p += 2; // dependsOn_ES_ID
  if (flags & 0x40) {
    if (p >= box.end) return null;
    p += 1 + bytes[p]; // URL
  }
  if (flags & 0x20) p += 2; // OCR_ES_ID
  if (p >= box.end || bytes[p] !== 0x04) return null; // DecoderConfigDescriptor
  const dc = descriptorLength(bytes, p + 1, box.end);
  if (!dc || dc.next >= box.end) return null;
  return bytes[dc.next];
}

/**
 * Walks the boxes wherever `moov` is. Requires exactly one track, a sound handler, an `mp4a`
 * sample entry and no fragments (`mvex` or `moof`); the length comes from `stts` and must agree
 * with the `mdhd` duration within half a second.
 */
export function readM4a(bytes: Uint8Array): M4aInfo | null {
  const top = boxes(bytes, 0, bytes.length);
  if (!top || top[0]?.type !== "ftyp") return null;
  if (top.some((b) => b.type === "moof")) return null;
  const moov = child(top, "moov");
  if (!moov || top.filter((b) => b.type === "moov").length !== 1) return null;
  const moovChildren = boxes(bytes, moov.body, moov.end);
  if (!moovChildren || child(moovChildren, "mvex")) return null;
  const tracks = moovChildren.filter((b) => b.type === "trak");
  if (tracks.length !== 1) return null;
  const mdia = child(boxes(bytes, tracks[0].body, tracks[0].end), "mdia");
  if (!mdia) return null;
  const mdiaChildren = boxes(bytes, mdia.body, mdia.end);
  const mdhd = child(mdiaChildren, "mdhd");
  const hdlr = child(mdiaChildren, "hdlr");
  const minf = child(mdiaChildren, "minf");
  if (!mdhd || !hdlr || !minf) return null;
  const dv = view(bytes);

  if (hdlr.body + 12 > hdlr.end || fourcc(bytes, hdlr.body + 8) !== "soun") return null;

  const version = bytes[mdhd.body];
  let timescale: number;
  let duration: number;
  if (version === 0) {
    if (mdhd.body + 20 > mdhd.end) return null;
    timescale = dv.getUint32(mdhd.body + 12);
    duration = dv.getUint32(mdhd.body + 16);
  } else if (version === 1) {
    if (mdhd.body + 32 > mdhd.end) return null;
    timescale = dv.getUint32(mdhd.body + 20);
    duration = Number(dv.getBigUint64(mdhd.body + 24));
  } else {
    return null;
  }
  if (!timescale) return null;

  const stbl = child(boxes(bytes, minf.body, minf.end), "stbl");
  if (!stbl) return null;
  const stblChildren = boxes(bytes, stbl.body, stbl.end);
  const stsd = child(stblChildren, "stsd");
  const stts = child(stblChildren, "stts");
  if (!stsd || !stts) return null;

  // stsd: version/flags (4), entry count (4), then sample entries.
  if (stsd.body + 8 > stsd.end || dv.getUint32(stsd.body + 4) !== 1) return null;
  const entries = boxes(bytes, stsd.body + 8, stsd.end);
  const entry = entries?.[0];
  if (!entry || entry.type !== "mp4a" || entry.body + 28 > entry.end) return null;
  // SampleEntry: reserved (6), data reference index (2); AudioSampleEntry: version (2),
  // revision (2), vendor (4), channels (2), sample size (2), pre-defined (2), reserved (2), rate (4, 16.16).
  const entryVersion = dv.getUint16(entry.body + 8);
  const channels = dv.getUint16(entry.body + 16);
  const sampleRate = dv.getUint32(entry.body + 24) >>> 16;
  const extra = entryVersion === 0 ? 0 : entryVersion === 1 ? 16 : entryVersion === 2 ? 36 : -1;
  if (extra < 0 || entry.body + 28 + extra > entry.end) return null;
  const esds = child(boxes(bytes, entry.body + 28 + extra, entry.end), "esds");
  const aac = esds !== null && esdsObjectType(bytes, esds) === 0x40;

  // stts: version/flags (4), entry count (4), then (sample count, sample delta) pairs.
  if (stts.body + 8 > stts.end) return null;
  const count = dv.getUint32(stts.body + 4);
  if (stts.body + 8 + count * 8 > stts.end) return null;
  let ticks = 0;
  for (let i = 0; i < count; i++) {
    const at = stts.body + 8 + i * 8;
    ticks += dv.getUint32(at) * dv.getUint32(at + 4);
  }
  const seconds = ticks / timescale;
  if (Math.abs(seconds - duration / timescale) > 0.5) return null;
  return { channels, sampleRate, seconds, aac };
}

/** The rules of 3.2 for an M4A source: AAC in MPEG-4, 1 or 2 channels, 8 to 48 kHz. */
export function inspectM4a(bytes: Uint8Array): Inspection {
  const info = readM4a(bytes);
  if (!info) return { valid: false, reason: "not_m4a" };
  if (!info.aac) return { valid: false, reason: "not_aac" };
  if (info.channels < 1 || info.channels > 2) return { valid: false, reason: "channels" };
  if (info.sampleRate < 8_000 || info.sampleRate > 48_000) return { valid: false, reason: "sample_rate" };
  if (!(info.seconds > 0)) return { valid: false, reason: "length" };
  return { valid: true, seconds: info.seconds };
}

export function inspectSource(format: "wav" | "m4a", bytes: Uint8Array): Inspection {
  try {
    return format === "wav" ? inspectWav(bytes) : inspectM4a(bytes);
  } catch {
    return { valid: false, reason: "damaged" };
  }
}
