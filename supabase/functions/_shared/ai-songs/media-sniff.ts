// The type of a result, decided from its first bytes, never from a header or a name (7.1).

export type SniffedType =
  | { contentType: "audio/mpeg"; ext: "mp3" }
  | { contentType: "audio/wav"; ext: "wav" }
  | { contentType: "audio/mp4"; ext: "m4a" };

const ascii = (bytes: Uint8Array, offset: number, text: string) =>
  bytes.length >= offset + text.length &&
  Array.from(text).every((char, i) => bytes[offset + i] === char.charCodeAt(0));

/** An MPEG-1/2/2.5 audio frame header: 11 sync bits, a valid version, a layer, a bitrate and a rate. */
function mpegFrame(bytes: Uint8Array): boolean {
  if (bytes.length < 4 || bytes[0] !== 0xff || (bytes[1] & 0xe0) !== 0xe0) return false;
  const version = (bytes[1] >> 3) & 0x03; // 01 is reserved
  const layer = (bytes[1] >> 1) & 0x03; // 00 is reserved (and is what AAC ADTS uses)
  const bitrate = (bytes[2] >> 4) & 0x0f; // 1111 is invalid
  const rate = (bytes[2] >> 2) & 0x03; // 11 is reserved
  return version !== 0x01 && layer !== 0x00 && bitrate !== 0x0f && rate !== 0x03;
}

export function sniffAudio(bytes: Uint8Array): SniffedType | null {
  if (ascii(bytes, 0, "ID3") || mpegFrame(bytes)) return { contentType: "audio/mpeg", ext: "mp3" };
  if (ascii(bytes, 0, "RIFF") && ascii(bytes, 8, "WAVE")) return { contentType: "audio/wav", ext: "wav" };
  if (ascii(bytes, 4, "ftyp")) return { contentType: "audio/mp4", ext: "m4a" };
  return null;
}
