import assert from "node:assert/strict";
import { sniffAudio } from "./media-sniff.ts";

const bytes = (...values: (number | string)[]) => {
  const out: number[] = [];
  for (const v of values) {
    if (typeof v === "string") for (const c of v) out.push(c.charCodeAt(0));
    else out.push(v);
  }
  return new Uint8Array(out);
};

Deno.test("sniff: MP3 with an ID3 tag", () => {
  assert.deepEqual(sniffAudio(bytes("ID3", 4, 0, 0, 0, 0, 0, 0)), { contentType: "audio/mpeg", ext: "mp3" });
});

Deno.test("sniff: MP3 frame sync without a tag", () => {
  // MPEG-1 Layer III, 128 kbit/s, 44.1 kHz.
  assert.deepEqual(sniffAudio(bytes(0xff, 0xfb, 0x90, 0x64)), { contentType: "audio/mpeg", ext: "mp3" });
  // MPEG-2 Layer III.
  assert.deepEqual(sniffAudio(bytes(0xff, 0xf3, 0x48, 0xc4)), { contentType: "audio/mpeg", ext: "mp3" });
});

Deno.test("sniff: a frame sync with reserved fields or AAC ADTS is not MP3", () => {
  assert.equal(sniffAudio(bytes(0xff, 0xf1, 0x50, 0x80)), null); // ADTS: layer 00
  assert.equal(sniffAudio(bytes(0xff, 0xeb, 0x90, 0x64)), null); // version 01 reserved
  assert.equal(sniffAudio(bytes(0xff, 0xfb, 0xf0, 0x64)), null); // bitrate 1111
  assert.equal(sniffAudio(bytes(0xff, 0xfb, 0x9c, 0x64)), null); // rate 11
  assert.equal(sniffAudio(bytes(0xff, 0xfb)), null); // too short
});

Deno.test("sniff: WAV and M4A", () => {
  assert.deepEqual(sniffAudio(bytes("RIFF", 0, 0, 0, 0, "WAVE", "fmt ")), { contentType: "audio/wav", ext: "wav" });
  assert.deepEqual(sniffAudio(bytes(0, 0, 0, 0x20, "ftyp", "M4A ")), { contentType: "audio/mp4", ext: "m4a" });
  assert.equal(sniffAudio(bytes("RIFF", 0, 0, 0, 0, "AVI ")), null);
});

Deno.test("sniff: HTML, JSON, XML and empty bodies are refused", () => {
  assert.equal(sniffAudio(bytes("<!DOCTYPE html><html>")), null);
  assert.equal(sniffAudio(bytes('{"error":"x"}')), null);
  assert.equal(sniffAudio(bytes("<?xml version")), null);
  assert.equal(sniffAudio(new Uint8Array(0)), null);
});
