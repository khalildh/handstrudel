// The Suno adapter (docs/ai-songs.md 6.7): speaks the Model Context Protocol to Suno's own MCP
// server, and ships switched off.
//
// HandStrudel's access to Suno is through Suno's MCP server, not a REST API. The transport is the
// public MCP specification (mcp-client.ts). What is NOT known here is everything Suno-specific:
// the server's address, how it authenticates, which tools it offers, their arguments and their
// results. All of that lives in ONE place, `SUNO_MCP_BINDINGS` below, which ships unbound (every
// tool name null, every mapping throwing "not bound", no hosts) with IMPLEMENTED false. The
// adapter is not ready, so even with the feature switched on and a key and URL stored, no job can
// be created and no credit spent.
//
// Whoever receives access follows "Finishing the Suno adapter" in docs/ai-songs.md (6.8): run
// `tools/suno-mcp-inspect.ts` against the server, fill the binding table from the server's own
// `tools/list` self-description and Suno's own documentation and terms only (never from community
// MCP servers, unofficial resellers or wrappers), add fixture tests, and only then set IMPLEMENTED.
//
// Settings: `SUNO_API_KEY` (sent as `Authorization: Bearer` to the MCP server only) and
// `SUNO_MCP_URL` (the server's endpoint; https, and its host must be one of the binding table's
// `serverHosts`, so a wrong setting can never send the key elsewhere). Neither is ever logged.
import { MCP_DEFAULT_TIMEOUT_MS, McpClient, type McpToolResult, mcpEndpoint } from "./mcp-client.ts";
import {
  type AISongProvider, type AISongRequest, type AISongSource, type DownloadLimits, type PollOutcome,
  ProviderCallError, type ProviderDeps, type ProviderState, type SubmitOutcome,
} from "./types.ts";

export const IMPLEMENTED = false; // flip only after SUNO_MCP_BINDINGS is filled from Suno's own server and documentation

/** What a binding sees when it builds a submit call. Only `jobId` identifies anything of ours. */
export type SunoGenerateInput = {
  jobId: string;
  stylePrompt: string;
  instrumental: boolean;
  /** `read()` for bytes, `url(seconds)` for a short-lived link (no longer than needed). */
  source: AISongSource;
  /** What the `prepare` step's `state` returned, or null when there is no prepare step. */
  prepared: ProviderState | null;
};

export type ToolArguments = Record<string, unknown>;

/** The one place that knows Suno's tools. Every entry must come from the server's `tools/list` and
 *  Suno's own documentation (docs/ai-songs.md 6.8). */
export type SunoMcpBindings = {
  /** Hosts SUNO_MCP_URL may name, exactly (no subdomains). Empty means none: not ready. */
  serverHosts: readonly string[];
  /** Documented hosts result audio links may point at; a name also covers its subdomains. */
  resultHosts: readonly string[];
  /** The submit time limit, sized for the slowest documented step (6.4, 6.8 step 6a). */
  submitTimeoutMs?: number;
  /** An optional step before generation that costs nothing (for example an upload). null: none.
   *  When set, the first submit calls it and answers `continue`; the next submit generates. */
  prepare: null | {
    tool: string | null;
    arguments(input: SunoGenerateInput): ToolArguments | Promise<ToolArguments>;
    /** The state the generate step needs (JSON, at most 2 048 bytes, never a key or a link that
     *  grants access to anything but the uploaded take). Throws for an answer it does not know. */
    state(result: McpToolResult): ProviderState;
    delaySeconds: number;
  };
  /** Starts a generation. */
  generate: {
    tool: string | null;
    arguments(input: SunoGenerateInput): ToolArguments | Promise<ToolArguments>;
    /** accepted / rejected / not_accepted from the tool's answer (including `isError` answers);
     *  throws for anything else, which the worker treats as "unknown" (6.5). */
    outcome(result: McpToolResult): SubmitOutcome;
  };
  /** Looks at a generation. */
  status: {
    tool: string | null;
    arguments(providerJobId: string): ToolArguments;
    outcome(result: McpToolResult): PollOutcome;
    /** The download link of one result in a status answer, or null if it has none (yet). */
    resultLink(result: McpToolResult, resultId: string): string | null;
  };
  /** Finds the generation started for `jobId` after an unknown submit, if the server can.
   *  null (or a null tool) only when Suno offers no such lookup (6.8 step 6). */
  lookup: null | {
    tool: string | null;
    arguments(jobId: string): ToolArguments;
    outcome(result: McpToolResult): { providerJobId: string } | null;
  };
};

const notBound = (what: string) => (): never => {
  throw new Error(`Suno MCP binding "${what}" is not bound`);
};

// ============================================================================================
// SUNO_MCP_BINDINGS: fill from Suno's own MCP server (`tools/list`, via tools/suno-mcp-inspect.ts)
// and Suno's own documentation and terms. Nothing here may be guessed or copied from a community
// or third-party "Suno MCP" server.
// ============================================================================================
export const SUNO_MCP_BINDINGS: SunoMcpBindings = {
  serverHosts: [],
  resultHosts: [],
  submitTimeoutMs: undefined,
  prepare: null,
  generate: { tool: null, arguments: notBound("generate.arguments"), outcome: notBound("generate.outcome") },
  status: {
    tool: null,
    arguments: notBound("status.arguments"),
    outcome: notBound("status.outcome"),
    resultLink: notBound("status.resultLink"),
  },
  lookup: { tool: null, arguments: notBound("lookup.arguments"), outcome: notBound("lookup.outcome") },
};

const named = (tool: string | null | undefined): tool is string => typeof tool === "string" && tool.trim() !== "";

/** True when every tool the adapter needs has a name and the hosts are listed. */
export function bindingsComplete(bindings: SunoMcpBindings): boolean {
  return named(bindings.generate.tool) && named(bindings.status.tool) &&
    (bindings.prepare === null || named(bindings.prepare.tool)) &&
    bindings.serverHosts.length > 0 && bindings.resultHosts.length > 0;
}

/** The MCP endpoint if the setting is a safe https URL whose host is exactly one of `serverHosts`. */
export function sunoEndpoint(mcpUrl: string | undefined, bindings: SunoMcpBindings): URL | null {
  const endpoint = mcpEndpoint(mcpUrl);
  if (!endpoint) return null;
  const host = endpoint.hostname.toLowerCase().replace(/\.$/, "");
  return bindings.serverHosts.some((entry) => entry.toLowerCase().replace(/\.$/, "") === host) ? endpoint : null;
}

/** The whole readiness rule: implemented, bound, a key, and an allowed MCP URL. */
export function sunoReady(settings: {
  implemented: boolean; bindings: SunoMcpBindings; apiKey: string | undefined; mcpUrl: string | undefined;
}): boolean {
  return settings.implemented && bindingsComplete(settings.bindings) && Boolean(settings.apiKey) &&
    sunoEndpoint(settings.mcpUrl, settings.bindings) !== null;
}

export type SunoSettings = {
  /** SUNO_MCP_URL. */
  mcpUrl?: string;
  /** Tests only; production always uses SUNO_MCP_BINDINGS. */
  bindings?: SunoMcpBindings;
  /** Tests only (scaled-down clocks): the per-call limit outside submit (default 15 s) and the
   *  window of one poll, recover or result lookup (default STEP_WINDOW_MS). */
  callTimeoutMs?: number;
  stepWindowMs?: number;
};

/** The submit window when the binding table names none; the same default advance.ts uses. */
export const DEFAULT_SUBMIT_WINDOW_MS = 20_000;
/** One poll, recover or result lookup (session open, the tool call and the close) must end inside
 *  the worker's 20 s race (advance.ts PROVIDER_TIMEOUT_MS), so nothing is left running behind it. */
export const STEP_WINDOW_MS = 18_000;
/** Closing a session is a courtesy; it never holds up a step for long. */
export const CLOSE_TIMEOUT_MS = 2_000;

/** An AbortSignal that fires after `ms`, with a way to clear its timer. */
function windowSignal(ms: number): { signal: AbortSignal; done(): void } {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(new Error("Suno MCP step time limit")), ms);
  return { signal: controller.signal, done: () => clearTimeout(timer) };
}

const MAX_ID_LENGTH = 256;

function checkedId(value: unknown, what: string): string {
  if (typeof value !== "string" || value.length === 0 || value.length > MAX_ID_LENGTH) {
    throw new Error(`Suno MCP binding gave an unusable ${what}`);
  }
  return value;
}

export function sunoProvider(apiKey: string | undefined, deps: ProviderDeps, settings: SunoSettings = {}): AISongProvider {
  const bindings = settings.bindings ?? SUNO_MCP_BINDINGS;
  const callTimeoutMs = settings.callTimeoutMs ?? MCP_DEFAULT_TIMEOUT_MS;
  const stepWindowMs = settings.stepWindowMs ?? STEP_WINDOW_MS;
  // Submit calls are bounded by the submit window (request.signal, sized by submitTimeoutMs in
  // advance.ts), not by the 15 s per-call default: a slow documented generate or upload must get
  // the whole window, or it would be cut off and wrongly treated as "unknown".
  const declaredSubmit = bindings.submitTimeoutMs;
  const submitCallMs = Math.max(callTimeoutMs,
    typeof declaredSubmit === "number" && Number.isFinite(declaredSubmit) ? declaredSubmit : DEFAULT_SUBMIT_WINDOW_MS);

  const open = (): McpClient => {
    const endpoint = sunoEndpoint(settings.mcpUrl, bindings);
    if (!apiKey || !endpoint) throw new Error("Suno MCP is not configured");
    return new McpClient({ fetch: deps.fetch, url: endpoint.toString(), token: apiKey, timeoutMs: callTimeoutMs });
  };

  /** One MCP session per provider call, closed (DELETE, best effort) when the call is done, so
   *  frequent polls do not leave sessions behind on the server. The close shares `signal`, so it
   *  never runs past the caller's window. */
  const withSession = async <T>(signal: AbortSignal, work: (mcp: McpClient) => Promise<T>): Promise<T> => {
    const mcp = open();
    try {
      return await work(mcp);
    } finally {
      await mcp.close(signal, CLOSE_TIMEOUT_MS);
    }
  };

  /** withSession inside a fresh step window (poll, recover and the result lookup get no caller signal). */
  const step = async <T>(work: (mcp: McpClient, signal: AbortSignal) => Promise<T>): Promise<T> => {
    const deadline = windowSignal(stepWindowMs);
    try {
      return await withSession(deadline.signal, (mcp) => work(mcp, deadline.signal));
    } finally {
      deadline.done();
    }
  };

  const tool = (name: string | null | undefined, what: string): string => {
    if (!named(name)) notBound(what)();
    return name as string;
  };

  const input = (request: AISongRequest, prepared: ProviderState | null): SunoGenerateInput => ({
    jobId: request.jobId, stylePrompt: request.stylePrompt, instrumental: request.instrumental,
    source: request.source, prepared,
  });

  /** Nothing costly was started: the call never reached a tool, or the server refused it unread. */
  const notStarted = (error: unknown): SubmitOutcome | null => {
    if (!(error instanceof ProviderCallError) || !error.notExecuted) return null;
    return error.retryAfterSeconds !== null ? { kind: "not_accepted", retryAfterSeconds: error.retryAfterSeconds }
                                            : { kind: "not_accepted" };
  };

  return {
    name: "suno",
    resultHosts: bindings.resultHosts,
    submitTimeoutMs: bindings.submitTimeoutMs,
    ready: () => sunoReady({ implemented: IMPLEMENTED, bindings, apiKey, mcpUrl: settings.mcpUrl }),

    async submit(request, state): Promise<SubmitOutcome> {
      const generateTool = tool(bindings.generate.tool, "generate.tool");
      const prepare = bindings.prepare;
      const prepared = prepare && state && typeof state.prepared === "object" && state.prepared !== null
        ? state.prepared as ProviderState : null;
      const signal = request.signal;
      return await withSession(signal, async (mcp): Promise<SubmitOutcome> => {
        try {
          // Opening the session starts nothing at Suno: any failure here means "not accepted".
          await mcp.connect(signal, submitCallMs);
        } catch (error) {
          return notStarted(error) ?? { kind: "not_accepted" };
        }
        if (prepare && !prepared) {
          const prepareTool = tool(prepare.tool, "prepare.tool");
          try {
            const result = await mcp.callTool(prepareTool, await prepare.arguments(input(request, null)), signal, submitCallMs);
            return { kind: "continue", state: { prepared: prepare.state(result) }, delaySeconds: prepare.delaySeconds };
          } catch (error) {
            // The prepare step costs nothing by definition (6.8 step 2), so a failure only delays.
            return notStarted(error) ?? { kind: "not_accepted" };
          }
        }
        let args: ToolArguments;
        try {
          args = await bindings.generate.arguments(input(request, prepared));
        } catch {
          return { kind: "not_accepted" }; // nothing was sent
        }
        let result: McpToolResult;
        try {
          result = await mcp.callTool(generateTool, args, signal, submitCallMs);
        } catch (error) {
          const outcome = notStarted(error);
          if (outcome) return outcome;
          throw error; // unknown: the generation may have started (6.5)
        }
        const outcome = bindings.generate.outcome(result);
        if (outcome.kind === "accepted") return { kind: "accepted", providerJobId: checkedId(outcome.providerJobId, "job id") };
        return outcome;
      });
    },

    async poll(providerJobId): Promise<PollOutcome> {
      const statusTool = tool(bindings.status.tool, "status.tool");
      return await step(async (mcp, signal): Promise<PollOutcome> => {
        const result = await mcp.callTool(statusTool, bindings.status.arguments(providerJobId), signal);
        const outcome = bindings.status.outcome(result);
        if (outcome.kind === "succeeded") {
          return {
            kind: "succeeded",
            results: outcome.results.map((r) => ({ id: checkedId(r.id, "result id"), seconds: r.seconds ?? null })),
          };
        }
        return outcome;
      });
    },

    async fetchResult(providerJobId, resultId, limits: DownloadLimits): Promise<Uint8Array> {
      const statusTool = tool(bindings.status.tool, "status.tool");
      const started = deps.now();
      // The session is closed before the download: the link is all the download needs.
      const link = await step(async (mcp, signal) => {
        const result = await mcp.callTool(statusTool, bindings.status.arguments(providerJobId), signal);
        return bindings.status.resultLink(result, resultId);
      });
      if (typeof link !== "string" || link === "") throw new Error("Suno result has no link");
      // The worker's race covers the whole call (advance.ts), so the download only gets what is left.
      const remaining = Math.max(1_000, limits.timeoutMs - Math.max(0, deps.now() - started));
      // deps.download is safeDownload bound to resultHosts; the link is never returned, logged or stored.
      return await deps.download(link, { ...limits, timeoutMs: Math.min(limits.timeoutMs, remaining) });
    },

    async recover(jobId) {
      const lookup = bindings.lookup;
      if (!lookup || !named(lookup.tool)) return null; // no documented lookup: an unknown submit fails the job
      const lookupTool = lookup.tool;
      return await step(async (mcp, signal) => {
        const found = lookup.outcome(await mcp.callTool(lookupTool, lookup.arguments(jobId), signal));
        return found ? { providerJobId: checkedId(found.providerJobId, "job id") } : null;
      });
    },
  };
}
