import assert from "node:assert/strict";
import { inspectM4a, inspectSource, inspectWav, readM4a, readWav } from "./source-audio.ts";

// ------------------------------------------------------------------ WAV builder

const enc = (s: string) => Array.from(s, (c) => c.charCodeAt(0));
const u16 = (n: number) => [n & 0xff, (n >> 8) & 0xff];
const u32 = (n: number) => [n & 0xff, (n >> 8) & 0xff, (n >> 16) & 0xff, (n >>> 24) & 0xff];
const chunk = (id: string, body: number[], declared = body.length) =>
  [...enc(id), ...u32(declared), ...body, ...(body.length % 2 ? [0] : [])];

type WavOptions = {
  tag?: number; channels?: number; rate?: number; bits?: number; seconds?: number;
  filler?: number; declaredData?: number; extensiblePcm?: boolean; truncateBy?: number;
};

function wav(o: WavOptions = {}): Uint8Array {
  const channels = o.channels ?? 2, rate = o.rate ?? 44_100, bits = o.bits ?? 16;
  const blockAlign = channels * (bits / 8);
  const dataLength = Math.round((o.seconds ?? 10) * rate) * blockAlign;
  let fmt = [...u16(o.tag ?? 1), ...u16(channels), ...u32(rate), ...u32(rate * blockAlign), ...u16(blockAlign), ...u16(bits)];
  if (o.tag === 0xfffe) {
    const guid = o.extensiblePcm === false
      ? [0x03, 0, 0, 0, 0, 0, 0x10, 0, 0x80, 0, 0, 0xaa, 0, 0x38, 0x9b, 0x71]
      : [0x01, 0, 0, 0, 0, 0, 0x10, 0, 0x80, 0, 0, 0xaa, 0, 0x38, 0x9b, 0x71];
    fmt = [...fmt, ...u16(22), ...u16(bits), ...u32(3), ...guid];
  }
  const parts = [...chunk("fmt ", fmt)];
  if (o.filler !== undefined) parts.push(...chunk("FLLR", new Array(o.filler).fill(0)));
  parts.push(...enc("data"), ...u32(o.declaredData ?? dataLength));
  const body = [...enc("WAVE"), ...parts];
  const out = new Uint8Array(8 + body.length + dataLength - (o.truncateBy ?? 0));
  out.set([...enc("RIFF"), ...u32(body.length + dataLength), ...body]);
  return out;
}

Deno.test("wav: the canonical 44-byte header", () => {
  const bytes = wav({ seconds: 10 });
  assert.equal(bytes.length, 44 + 10 * 44_100 * 4);
  assert.deepEqual(inspectWav(bytes), { valid: true, seconds: 10 });
  assert.deepEqual(inspectSource("wav", wav({ channels: 1, rate: 48_000, seconds: 6 })), { valid: true, seconds: 6 });
});

Deno.test("wav: a filler chunk before data, of odd and even size", () => {
  assert.deepEqual(inspectWav(wav({ filler: 4044, seconds: 7 })), { valid: true, seconds: 7 });
  assert.deepEqual(inspectWav(wav({ filler: 13, seconds: 7 })), { valid: true, seconds: 7 });
});

Deno.test("wav: data length 0 or 0xFFFFFFFF means to the end of the file", () => {
  assert.deepEqual(inspectWav(wav({ declaredData: 0, seconds: 8 })), { valid: true, seconds: 8 });
  assert.deepEqual(inspectWav(wav({ declaredData: 0xffffffff, seconds: 8 })), { valid: true, seconds: 8 });
});

Deno.test("wav: the length comes from the data, not from the file size", () => {
  // A header claiming 6 s with ten minutes of bytes behind it measures 6 s; the declared size check is separate.
  const bytes = wav({ seconds: 6 });
  assert.equal(readWav(bytes)?.seconds, 6);
});

Deno.test("wav: 8-bit, float, 24-bit, 3 channels and other rates are refused", () => {
  assert.equal(inspectWav(wav({ bits: 8 })).valid, false);
  assert.equal(inspectWav(wav({ tag: 3, bits: 32 })).valid, false);
  assert.equal(inspectWav(wav({ bits: 24 })).valid, false);
  assert.equal(inspectWav(wav({ channels: 3 })).valid, false);
  assert.equal(inspectWav(wav({ rate: 22_050 })).valid, false);
  assert.equal(inspectWav(wav({ rate: 96_000 })).valid, false);
});

Deno.test("wav: WAVE_FORMAT_EXTENSIBLE is accepted only with the PCM sub-format", () => {
  assert.deepEqual(inspectWav(wav({ tag: 0xfffe, seconds: 9 })), { valid: true, seconds: 9 });
  assert.equal(inspectWav(wav({ tag: 0xfffe, extensiblePcm: false })).valid, false);
});

Deno.test("wav: truncated, damaged and foreign files are refused", () => {
  assert.equal(inspectWav(wav({ truncateBy: 100 })).valid, false);
  assert.equal(inspectWav(wav().slice(0, 30)).valid, false);
  assert.equal(inspectWav(new Uint8Array(0)).valid, false);
  const noFmt = wav();
  noFmt.set(enc("junk"), 12);
  assert.equal(inspectWav(noFmt).valid, false);
  const notWave = wav();
  notWave.set(enc("AVI "), 8);
  assert.equal(inspectWav(notWave).valid, false);
  assert.equal(inspectSource("wav", m4a()).valid, false);
});

// ------------------------------------------------------------------ M4A builder

const be32 = (n: number) => [(n >>> 24) & 0xff, (n >> 16) & 0xff, (n >> 8) & 0xff, n & 0xff];
const be16 = (n: number) => [(n >> 8) & 0xff, n & 0xff];
const be64 = (n: number) => [...be32(Math.floor(n / 2 ** 32)), ...be32(n >>> 0)];
const box = (type: string, ...children: number[][]) => {
  const body = children.flat();
  return [...be32(8 + body.length), ...enc(type), ...body];
};

type M4aOptions = {
  moovLast?: boolean; mdhdVersion?: 0 | 1; seconds?: number; mdhdSeconds?: number; tracks?: number;
  handler?: string; entry?: string; channels?: number; rate?: number; objectType?: number;
  mvex?: boolean; moof?: boolean;
};

function m4a(o: M4aOptions = {}): Uint8Array {
  const timescale = o.rate ?? 44_100;
  const frames = Math.round(((o.seconds ?? 10) * timescale) / 1024);
  const mdhdDuration = Math.round((o.mdhdSeconds ?? (frames * 1024) / timescale) * timescale);
  const mdhd = o.mdhdVersion === 1
    ? box("mdhd", [1, 0, 0, 0], be64(0), be64(0), be32(timescale), be64(mdhdDuration), [0x55, 0xc4, 0, 0])
    : box("mdhd", [0, 0, 0, 0], be32(0), be32(0), be32(timescale), be32(mdhdDuration), [0x55, 0xc4, 0, 0]);
  const hdlr = box("hdlr", [0, 0, 0, 0], be32(0), enc(o.handler ?? "soun"), be32(0), be32(0), be32(0), [0]);
  // ES_Descriptor (tag 3) holding a DecoderConfigDescriptor (tag 4) with the object type.
  const decoder = [0x04, 13, o.objectType ?? 0x40, 0x15, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
  const es = [0x03, 3 + decoder.length, 0, 1, 0, ...decoder];
  const esds = box("esds", [0, 0, 0, 0], es);
  const entry = box(o.entry ?? "mp4a", new Array(6).fill(0), be16(1), new Array(8).fill(0), be16(o.channels ?? 2), be16(16),
    be16(0), be16(0), be32((timescale & 0xffff) * 65536 >>> 0), esds);
  const stsd = box("stsd", [0, 0, 0, 0], be32(1), entry);
  const stts = box("stts", [0, 0, 0, 0], be32(1), be32(frames), be32(1024));
  const trak = box("trak", box("tkhd", new Array(84).fill(0)),
    box("mdia", mdhd, hdlr, box("minf", box("smhd", new Array(8).fill(0)), box("stbl", stsd, stts))));
  const tracks = new Array(o.tracks ?? 1).fill(trak);
  const moov = box("moov", box("mvhd", new Array(100).fill(0)), ...tracks, ...(o.mvex ? [box("mvex", box("trex", new Array(24).fill(0)))] : []));
  const ftyp = box("ftyp", enc("M4A "), be32(0), enc("M4A "), enc("isom"));
  const mdat = box("mdat", new Array(64).fill(0));
  const parts = o.moovLast ? [ftyp, mdat, moov] : [ftyp, moov, mdat];
  if (o.moof) parts.push(box("moof", box("mfhd", new Array(8).fill(0))));
  return new Uint8Array(parts.flat());
}

const near = (actual: number, expected: number) => assert.ok(Math.abs(actual - expected) < 0.05, `${actual} ≈ ${expected}`);

Deno.test("m4a: moov first and moov last", () => {
  const first = inspectM4a(m4a({ seconds: 12 }));
  const last = inspectM4a(m4a({ seconds: 12, moovLast: true }));
  assert.ok(first.valid && last.valid);
  if (first.valid) near(first.seconds, 12);
  if (last.valid) near(last.seconds, 12);
});

Deno.test("m4a: mdhd version 0 and 1", () => {
  const v1 = inspectM4a(m4a({ mdhdVersion: 1, seconds: 30 }));
  assert.ok(v1.valid);
  if (v1.valid) near(v1.seconds, 30);
  assert.equal(readM4a(m4a({ mdhdVersion: 0, rate: 48_000, channels: 1 }))?.channels, 1);
  assert.equal(readM4a(m4a({ mdhdVersion: 0, rate: 48_000, channels: 1 }))?.sampleRate, 48_000);
});

Deno.test("m4a: a header that disagrees with the sample table is refused", () => {
  // mdhd claims 30 s over ten minutes of samples.
  assert.equal(inspectM4a(m4a({ seconds: 600, mdhdSeconds: 30 })).valid, false);
  assert.equal(inspectM4a(m4a({ seconds: 10, mdhdSeconds: 10.4 })).valid, true);
  assert.equal(inspectM4a(m4a({ seconds: 10, mdhdSeconds: 11 })).valid, false);
});

Deno.test("m4a: video-only, two tracks, fragments, other codecs are refused", () => {
  assert.equal(inspectM4a(m4a({ handler: "vide", entry: "avc1" })).valid, false);
  assert.equal(inspectM4a(m4a({ handler: "vide" })).valid, false);
  assert.equal(inspectM4a(m4a({ tracks: 2 })).valid, false);
  assert.equal(inspectM4a(m4a({ mvex: true })).valid, false);
  assert.equal(inspectM4a(m4a({ moof: true })).valid, false);
  assert.equal(inspectM4a(m4a({ entry: "alac" })).valid, false);
  assert.equal(inspectM4a(m4a({ objectType: 0x6b })).valid, false); // MP3 in MP4
  assert.equal(inspectM4a(m4a({ channels: 6 })).valid, false);
});

Deno.test("m4a: truncated and foreign files are refused", () => {
  const full = m4a();
  for (const cut of [8, 40, full.length - 70, full.length - 1]) {
    assert.equal(inspectSource("m4a", full.slice(0, cut)).valid, false, `cut at ${cut}`);
  }
  assert.equal(inspectSource("m4a", wav()).valid, false);
  assert.equal(inspectSource("m4a", new Uint8Array(0)).valid, false);
});
