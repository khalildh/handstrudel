// The shape rule for the style of an AI song (docs/ai-songs.md 8.4). Whether a preset exists and
// whether own text is on the block list is decided in SQL.
import { AISongError } from "./types.ts";

const PRESET = /^[a-z0-9_]{1,24}$/;
const TEXT = /^[\p{L}\p{M}\p{Nd} ,.'’\-&/+#()!]+$/u;

export type Style = { preset: string; text: null } | { preset: null; text: string };

/** Exactly one of `{ preset }` or `{ text }`; anything else is STYLE_INVALID. */
export function validateStyle(input: unknown): Style {
  if (!input || typeof input !== "object" || Array.isArray(input)) throw new AISongError("STYLE_INVALID");
  const record = input as Record<string, unknown>;
  const keys = Object.keys(record).filter((key) => record[key] !== undefined && record[key] !== null);
  if (keys.length !== 1) throw new AISongError("STYLE_INVALID");
  if (keys[0] === "preset") {
    const preset = record.preset;
    if (typeof preset !== "string" || !PRESET.test(preset)) throw new AISongError("STYLE_INVALID");
    return { preset, text: null };
  }
  if (keys[0] === "text") {
    const raw = record.text;
    if (typeof raw !== "string" || raw.length > 500) throw new AISongError("STYLE_INVALID");
    const text = raw.replace(/\s+/gu, " ").trim();
    const codePoints = Array.from(text).length;
    if (codePoints < 3 || codePoints > 120 || !TEXT.test(text)) throw new AISongError("STYLE_INVALID");
    return { preset: null, text };
  }
  throw new AISongError("STYLE_INVALID");
}
