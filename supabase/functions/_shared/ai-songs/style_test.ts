import assert from "node:assert/strict";
import { validateStyle } from "./style.ts";
import { AISongError } from "./types.ts";

const refused = (input: unknown) =>
  assert.throws(() => validateStyle(input), (e) => e instanceof AISongError && e.code === "STYLE_INVALID" && e.status === 422);

Deno.test("style: presets match the id shape; existence is SQL's job", () => {
  assert.deepEqual(validateStyle({ preset: "lofi" }), { preset: "lofi", text: null });
  assert.deepEqual(validateStyle({ preset: "a_b_9" }), { preset: "a_b_9", text: null });
  assert.deepEqual(validateStyle({ preset: "x".repeat(24) }), { preset: "x".repeat(24), text: null });
  refused({ preset: "x".repeat(25) });
  refused({ preset: "" });
  refused({ preset: "Lofi" });
  refused({ preset: "lo-fi" });
  refused({ preset: 3 });
});

Deno.test("style: exactly one of preset and text", () => {
  refused({ preset: "lofi", text: "dreamy synth pop" });
  refused({});
  refused({ preset: null, text: null });
  refused({ other: "x" });
  refused(null);
  refused("lofi");
  refused(["lofi"]);
  // A null partner is the same as an absent one.
  assert.deepEqual(validateStyle({ preset: "pop", text: null }), { preset: "pop", text: null });
});

Deno.test("style: own text collapses whitespace and trims", () => {
  assert.deepEqual(validateStyle({ text: "  dreamy \n\t synth   pop " }), { preset: null, text: "dreamy synth pop" });
  assert.equal(validateStyle({ text: "lo-fi & jazz / 90s (warm) #1, it's ok! +more’s." }).text,
    "lo-fi & jazz / 90s (warm) #1, it's ok! +more’s.");
});

Deno.test("style: length is 3 to 120 code points after collapsing", () => {
  refused({ text: "ab" });
  assert.equal(validateStyle({ text: "  a  b  " }).text, "a b");
  refused({ text: "  a   " });
  assert.equal(validateStyle({ text: "abc" }).text, "abc");
  assert.equal(validateStyle({ text: "a".repeat(120) }).text, "a".repeat(120));
  refused({ text: "a".repeat(121) });
  // Combining marks count as code points: "é" written as e + U+0301 is two.
  assert.equal(validateStyle({ text: "ée" }).text, "ée");
  refused({ text: "é" });
  // Over 500 UTF-16 units as received is refused before collapsing.
  refused({ text: `abc${" ".repeat(498)}` });
  assert.equal(validateStyle({ text: `abc${" ".repeat(497)}` }).text, "abc");
});

Deno.test("style: letters of any script, digits, and the listed punctuation only", () => {
  assert.equal(validateStyle({ text: "Ballade für Klavier" }).text, "Ballade für Klavier");
  assert.equal(validateStyle({ text: "日本のポップ" }).text, "日本のポップ");
  assert.equal(validateStyle({ text: "مزاج هادئ" }).text, "مزاج هادئ");
  refused({ text: "happy 🎹 piano" }); // emoji
  refused({ text: "see https://x.y" }); // ':' is not allowed
  refused({ text: "cool_beat" });
  refused({ text: "a\"quoted\" style" });
  refused({ text: "50% faster" });
  refused({ text: "<b>bold</b>" });
  refused({ text: 42 });
});
