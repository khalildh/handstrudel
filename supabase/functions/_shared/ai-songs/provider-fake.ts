// The fake provider (docs/ai-songs.md 6.6): tests, UI work, and the owner's rehearsal in production
// before Suno access exists. Reachable only by `tester_ids` (SQL). No network call, no state: the
// provider job id carries the scenario, the submission time and the job id, and `poll` computes its
// answer from that and the injected clock.
import type { AISongProvider, DownloadLimits, PollOutcome, ProviderDeps, SubmitOutcome } from "./types.ts";

export const FAKE_SCENARIOS = ["fake-one", "fake-slow", "fake-steps", "fake-reject", "fake-busy", "fake-fail", "fake-stuck"] as const;
type Scenario = typeof FAKE_SCENARIOS[number] | "default";

export function fakeScenario(stylePrompt: string): Scenario {
  const prompt = stylePrompt.trim().toLowerCase();
  return FAKE_SCENARIOS.find((name) => prompt.startsWith(name)) ?? "default";
}

const parse = (providerJobId: string) => {
  const match = /^fake:([a-z-]+):(\d+):([0-9a-f-]{36})$/.exec(providerJobId);
  if (!match) throw new Error("fake: unknown job");
  return { scenario: match[1] as Scenario, submittedAt: Number(match[2]) };
};

export function fakeProvider(deps: Pick<ProviderDeps, "now">): AISongProvider {
  return {
    name: "fake",
    resultHosts: [],
    ready: () => true,

    async submit(request, state): Promise<SubmitOutcome> {
      const scenario = fakeScenario(request.stylePrompt);
      if (scenario === "fake-reject") return { kind: "rejected" };
      if (scenario === "fake-busy") return { kind: "not_accepted" };
      if (scenario === "fake-steps") {
        const step = typeof state?.step === "number" ? state.step : 0;
        if (step < 2) return { kind: "continue", state: { step: step + 1 }, delaySeconds: 1 };
      }
      return { kind: "accepted", providerJobId: `fake:${scenario}:${deps.now()}:${request.jobId.toLowerCase()}` };
    },

    async poll(providerJobId): Promise<PollOutcome> {
      const { scenario, submittedAt } = parse(providerJobId);
      const elapsed = deps.now() - submittedAt;
      switch (scenario) {
        case "fake-stuck":
          return { kind: "pending" };
        case "fake-fail":
          return elapsed < 15_000 ? { kind: "pending" } : { kind: "failed", reason: "error" };
        case "fake-slow":
          return elapsed < 120_000 ? { kind: "pending" } : { kind: "succeeded", results: two() };
        case "fake-one":
          return elapsed < 15_000 ? { kind: "pending" } : { kind: "succeeded", results: [{ id: "a", seconds: 8 }] };
        default:
          return elapsed < 15_000 ? { kind: "pending" } : { kind: "succeeded", results: two() };
      }
    },

    async fetchResult(providerJobId, resultId, limits: DownloadLimits): Promise<Uint8Array> {
      parse(providerJobId);
      if (resultId !== "a" && resultId !== "b") throw new Error("fake: unknown result");
      const wav = sineWav(resultId === "a" ? 440 : 660, 8, 22_050);
      if (wav.byteLength > limits.maxBytes) throw new Error("fake: over the size limit");
      return wav;
    },

    recover: async () => null,
  };
}

const two = () => [{ id: "a", seconds: 8 }, { id: "b", seconds: 8 }];

/** A mono 16-bit PCM WAV of a sine tone. */
export function sineWav(frequency: number, seconds: number, sampleRate: number): Uint8Array {
  const frames = Math.round(seconds * sampleRate);
  const data = frames * 2;
  const bytes = new Uint8Array(44 + data);
  const dv = new DataView(bytes.buffer);
  const text = (offset: number, value: string) => {
    for (let i = 0; i < value.length; i++) bytes[offset + i] = value.charCodeAt(i);
  };
  text(0, "RIFF");
  dv.setUint32(4, 36 + data, true);
  text(8, "WAVE");
  text(12, "fmt ");
  dv.setUint32(16, 16, true);
  dv.setUint16(20, 1, true); // PCM
  dv.setUint16(22, 1, true); // mono
  dv.setUint32(24, sampleRate, true);
  dv.setUint32(28, sampleRate * 2, true);
  dv.setUint16(32, 2, true);
  dv.setUint16(34, 16, true);
  text(36, "data");
  dv.setUint32(40, data, true);
  for (let i = 0; i < frames; i++) {
    dv.setInt16(44 + i * 2, Math.round(Math.sin((2 * Math.PI * frequency * i) / sampleRate) * 0.3 * 32767), true);
  }
  return bytes;
}
