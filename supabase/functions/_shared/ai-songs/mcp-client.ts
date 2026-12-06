// A small, dependency-free client for the Model Context Protocol's Streamable HTTP transport, as
// the public MCP specification (modelcontextprotocol.io, "Transports" and "Lifecycle") defines it:
// JSON-RPC 2.0 messages POSTed to one endpoint, each answered either as `application/json` or as a
// `text/event-stream` that carries the answer (possibly after notifications and requests of the
// server's own, which this client ignores). Used by the Suno adapter (docs/ai-songs.md 6.7) and by
// `tools/suno-mcp-inspect.ts`.
//
// What it does: `initialize` with protocol version negotiation, `notifications/initialized`,
// `Mcp-Session-Id` and `MCP-Protocol-Version` headers, one transparent re-initialize when the server
// answers 404 for an expired session, `tools/list` with cursor pagination, `tools/call`, a time
// limit on every call (15 s unless the caller names another, combined with the caller's
// AbortSignal), a byte limit on every answer, and
// an optional `Authorization: Bearer` token. What it deliberately does not do: the GET stream for
// server-initiated messages, resuming a broken stream (`Last-Event-ID`), sampling, roots,
// elicitation, or answering the server's own requests (it declares no client capabilities).
//
// All network goes through `safeRequest` (safe-fetch.ts) bound to the endpoint's exact host, so
// the token cannot be sent to any other host, and redirects are refused. The token never appears
// in an error, and nothing here logs. Failures are `ProviderCallError`s (types.ts) whose code,
// HTTP status and JSON-RPC code are safe to log.
//
// Pure TypeScript with injected fetch: loads under Node's test runner and Deno alike.
import { checkLink, safeRequest, UnsafeLinkError } from "./safe-fetch.ts";
import { ProviderCallError } from "./types.ts";

/** Newest first. The first is offered; any of them is accepted if the server answers with it. */
export const MCP_PROTOCOL_VERSIONS = ["2025-11-25", "2025-06-18", "2025-03-26"] as const;
export const MCP_CLIENT_INFO = { name: "handstrudel-ai-songs", version: "1.0.3" } as const;
export const MCP_DEFAULT_TIMEOUT_MS = 15_000;
export const MCP_MAX_RESPONSE_BYTES = 1_048_576;
const MAX_TOOL_PAGES = 50;

/** JSON-RPC errors that mean the server did not run the request (parse error, invalid request,
 *  method not found, invalid params, which is also MCP's answer for an unknown tool). */
const NOT_EXECUTED_RPC = new Set([-32700, -32600, -32601, -32602]);

export type McpTool = {
  name: string;
  title?: string;
  description?: string;
  inputSchema?: unknown;
  outputSchema?: unknown;
  annotations?: unknown;
};

export type McpContent = { type: string; [key: string]: unknown };

export type McpToolResult = {
  content: McpContent[];
  structuredContent: Record<string, unknown> | null;
  isError: boolean;
};

export type McpServerInfo = {
  protocolVersion: string;
  serverInfo: Record<string, unknown> | null;
  capabilities: Record<string, unknown>;
  instructions: string | null;
};

export type McpClientOptions = {
  fetch: typeof fetch;
  /** The server's MCP endpoint. Must pass `mcpEndpoint`. */
  url: string;
  /** Sent as `Authorization: Bearer <token>` to the endpoint's host only. Never logged or echoed. */
  token?: string;
  /** Per call, unless the caller's signal ends it sooner. */
  timeoutMs?: number;
  maxResponseBytes?: number;
};

/** The endpoint as a URL if it is https, without credentials, port, IP literal or fragment; else null. */
export function mcpEndpoint(raw: string | null | undefined): URL | null {
  if (typeof raw !== "string" || raw.trim() === "") return null;
  try {
    const parsed = new URL(raw.trim());
    if (parsed.hash !== "") return null;
    return checkLink(parsed.toString(), [parsed.hostname], { exact: true });
  } catch {
    return null;
  }
}

type RpcMessage = { jsonrpc?: unknown; id?: unknown; method?: unknown; result?: unknown; error?: unknown };

const isObject = (value: unknown): value is Record<string, unknown> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

const fail = (code: string, details: ConstructorParameters<typeof ProviderCallError>[1]) =>
  new ProviderCallError(code, details);

export class McpClient {
  private readonly fetchImpl: typeof fetch;
  private readonly endpoint: URL;
  private readonly host: string;
  private readonly token: string | undefined;
  private readonly timeoutMs: number;
  private readonly maxBytes: number;
  private sessionId: string | null = null;
  private protocolVersion: string | null = null;
  private opening: Promise<McpServerInfo> | null = null;
  private nextId = 1;
  /** What the server said about itself at `initialize`, once connected. */
  info: McpServerInfo | null = null;

  constructor(options: McpClientOptions) {
    const endpoint = mcpEndpoint(options.url);
    if (!endpoint) throw fail("bad_endpoint", { transient: false, notExecuted: true });
    this.fetchImpl = options.fetch;
    this.endpoint = endpoint;
    this.host = endpoint.hostname;
    this.token = options.token || undefined;
    this.timeoutMs = options.timeoutMs ?? MCP_DEFAULT_TIMEOUT_MS;
    this.maxBytes = options.maxResponseBytes ?? MCP_MAX_RESPONSE_BYTES;
  }

  /** Opens the session once; later calls share it. A failed open is forgotten, so the next call retries.
   *  `timeoutMs` replaces the client's per-call limit for this open (each of its two messages). */
  connect(signal?: AbortSignal, timeoutMs?: number): Promise<McpServerInfo> {
    if (!this.opening) {
      this.opening = this.initialize(signal, timeoutMs ?? this.timeoutMs).catch((error) => {
        this.opening = null;
        throw error;
      });
    }
    return this.opening;
  }

  /** Every tool the server lists, following `nextCursor`. */
  async listTools(signal?: AbortSignal): Promise<McpTool[]> {
    await this.connect(signal);
    const tools: McpTool[] = [];
    const seen = new Set<string>();
    let cursor: string | undefined;
    for (let page = 0; page < MAX_TOOL_PAGES; page++) {
      const result = await this.request("tools/list", cursor === undefined ? {} : { cursor }, signal);
      if (!isObject(result) || !Array.isArray(result.tools)) throw fail("bad_result", { transient: false });
      for (const tool of result.tools) {
        if (isObject(tool) && typeof tool.name === "string") tools.push(tool as McpTool);
      }
      const next = result.nextCursor;
      if (typeof next !== "string" || next === "") return tools;
      if (seen.has(next)) throw fail("cursor_loop", { transient: false });
      seen.add(next);
      cursor = next;
    }
    throw fail("too_many_pages", { transient: false });
  }

  /** Calls a tool. A tool's own failure comes back with `isError: true`; a protocol failure throws.
   *  `timeoutMs` replaces the client's per-call limit for this call (the signal still applies), for
   *  a caller whose own window is longer, such as the Suno adapter's submit. */
  async callTool(name: string, args: Record<string, unknown>, signal?: AbortSignal, timeoutMs?: number):
    Promise<McpToolResult> {
    const limit = timeoutMs ?? this.timeoutMs;
    await this.connect(signal, limit);
    const result = await this.request("tools/call", { name, arguments: args }, signal, limit);
    if (!isObject(result)) throw fail("bad_result", { transient: false });
    const content = Array.isArray(result.content)
      ? result.content.filter((block): block is McpContent => isObject(block) && typeof block.type === "string")
      : [];
    return {
      content,
      structuredContent: isObject(result.structuredContent) ? result.structuredContent : null,
      isError: result.isError === true,
    };
  }

  /** Ends the session (DELETE with its id), best effort. The server may answer 405; that is fine.
   *  Never throws. */
  async close(signal?: AbortSignal, timeoutMs?: number): Promise<void> {
    const sessionId = this.sessionId;
    this.reset();
    if (!sessionId) return;
    const deadline = withDeadline(signal, timeoutMs ?? this.timeoutMs);
    try {
      const response = await safeRequest(this.fetchImpl, this.endpoint.toString(), [this.host], {
        method: "DELETE", headers: this.headers(sessionId), signal: deadline.signal,
      });
      await response.body?.cancel().catch(() => {});
    } catch {
      // Closing is a courtesy; the server expires sessions on its own.
    } finally {
      deadline.done();
    }
  }

  private reset() {
    this.sessionId = null;
    this.protocolVersion = null;
    this.opening = null;
    this.info = null;
  }

  private async initialize(signal: AbortSignal | undefined, timeoutMs: number): Promise<McpServerInfo> {
    this.sessionId = null;
    this.protocolVersion = null;
    const { result, response } = await this.exchange("initialize", {
      protocolVersion: MCP_PROTOCOL_VERSIONS[0],
      capabilities: {},
      clientInfo: { ...MCP_CLIENT_INFO },
    }, signal, timeoutMs);
    if (!isObject(result) || typeof result.protocolVersion !== "string") {
      throw fail("bad_initialize", { transient: false, notExecuted: true });
    }
    if (!(MCP_PROTOCOL_VERSIONS as readonly string[]).includes(result.protocolVersion)) {
      throw fail("protocol_version", { transient: false, notExecuted: true });
    }
    const sessionId = response.headers.get("Mcp-Session-Id");
    if (sessionId !== null && !/^[\x21-\x7e]{1,1024}$/.test(sessionId)) {
      throw fail("bad_session_id", { transient: false, notExecuted: true });
    }
    this.sessionId = sessionId;
    this.protocolVersion = result.protocolVersion;
    await this.notify("notifications/initialized", signal, timeoutMs);
    this.info = {
      protocolVersion: result.protocolVersion,
      serverInfo: isObject(result.serverInfo) ? result.serverInfo : null,
      capabilities: isObject(result.capabilities) ? result.capabilities : {},
      instructions: typeof result.instructions === "string" ? result.instructions : null,
    };
    return this.info;
  }

  private headers(sessionId = this.sessionId): Record<string, string> {
    const headers: Record<string, string> = {
      "Content-Type": "application/json",
      "Accept": "application/json, text/event-stream",
    };
    if (this.token) headers["Authorization"] = `Bearer ${this.token}`;
    if (sessionId) headers["Mcp-Session-Id"] = sessionId;
    if (this.protocolVersion) headers["MCP-Protocol-Version"] = this.protocolVersion;
    return headers;
  }

  private async request(method: string, params: Record<string, unknown>, signal?: AbortSignal,
                        timeoutMs = this.timeoutMs): Promise<unknown> {
    try {
      return (await this.exchange(method, params, signal, timeoutMs)).result;
    } catch (error) {
      // 404 with a session id: the server ended the session and did not act on the request
      // (MCP "Session Management"). Open a new one and send the request once more.
      if (error instanceof ProviderCallError && error.code === "session_expired") {
        this.reset();
        try {
          await this.connect(signal, timeoutMs);
        } catch (reopen) {
          // Neither the expired request nor initialize runs a tool: whatever went wrong while
          // reopening, the request itself was certainly not executed.
          if (reopen instanceof ProviderCallError && !reopen.notExecuted) {
            throw fail(reopen.code, {
              transient: reopen.transient, notExecuted: true, http: reopen.http, rpcCode: reopen.rpcCode,
              retryAfterSeconds: reopen.retryAfterSeconds,
            });
          }
          throw reopen;
        }
        return (await this.exchange(method, params, signal, timeoutMs)).result;
      }
      throw error;
    }
  }

  private async notify(method: string, signal: AbortSignal | undefined, timeoutMs: number): Promise<void> {
    const deadline = withDeadline(signal, timeoutMs);
    try {
      const response = await this.post({ jsonrpc: "2.0", method }, deadline.signal);
      await response.body?.cancel().catch(() => {});
      if (response.status !== 202 && response.status !== 200 && response.status !== 204) {
        throw statusError(response, this.sessionId !== null);
      }
    } finally {
      deadline.done();
    }
  }

  private async exchange(method: string, params: Record<string, unknown>, signal?: AbortSignal,
                         timeoutMs = this.timeoutMs): Promise<{ result: unknown; response: Response }> {
    const id = this.nextId++;
    const deadline = withDeadline(signal, timeoutMs);
    try {
      const response = await this.post({ jsonrpc: "2.0", id, method, params }, deadline.signal);
      if (response.status !== 200) {
        await response.body?.cancel().catch(() => {});
        throw statusError(response, this.sessionId !== null && method !== "initialize");
      }
      const type = (response.headers.get("Content-Type") ?? "").split(";")[0].trim().toLowerCase();
      let message: RpcMessage;
      if (type === "application/json") {
        message = pickResponse(parseJson(await readText(response, this.maxBytes, deadline.signal)), id);
      } else if (type === "text/event-stream") {
        message = await readEventStream(response, id, this.maxBytes, deadline.signal);
      } else {
        await response.body?.cancel().catch(() => {});
        throw fail("bad_content_type", { transient: false, http: 200 });
      }
      if (message.error !== undefined) {
        const rpcCode = isObject(message.error) && typeof message.error.code === "number" ? message.error.code : null;
        const detail = isObject(message.error) ? errorHint(message.error.message) : null;
        throw fail("rpc_error", {
          transient: false, rpcCode, notExecuted: rpcCode !== null && NOT_EXECUTED_RPC.has(rpcCode), detail,
        });
      }
      return { result: message.result, response };
    } catch (error) {
      throw asCallError(error, deadline.signal);
    } finally {
      deadline.done();
    }
  }

  private async post(body: unknown, signal: AbortSignal): Promise<Response> {
    try {
      return await safeRequest(this.fetchImpl, this.endpoint.toString(), [this.host], {
        method: "POST", headers: this.headers(), body: JSON.stringify(body), signal,
      });
    } catch (error) {
      if (error instanceof UnsafeLinkError) {
        // A refused redirect may follow a request the server acted on; an unsafe endpoint was never sent.
        throw fail(error.message.includes("redirect") ? "redirect_refused" : "unsafe_endpoint",
                   { transient: false, notExecuted: !error.message.includes("redirect") });
      }
      if (signal.aborted) throw fail("timeout", { transient: true });
      throw fail("network", { transient: true });
    }
  }
}

/** Words an error message may name, kept as `ProviderCallError.detail` instead of the message. */
export const ERROR_HINTS = [
  "quota_exceeded", "insufficient_credits", "rate_limited", "feature_not_on_plan", "requires_credit",
  "invalid_grant", "forbidden", "not_found", "conflict",
] as const;

/** The first hint word in `text`, else `status_<NNN>` for an HTTP-like status in it, else null.
 *  Only this fixed vocabulary ever leaves a message. */
export function errorHint(text: unknown): string | null {
  if (typeof text !== "string" || text === "") return null;
  const lower = text.slice(0, 4_096).toLowerCase();
  for (const hint of ERROR_HINTS) if (lower.includes(hint)) return hint;
  const status = /(?:^|[^0-9])([45][0-9]{2})(?![0-9])/.exec(lower);
  return status ? `status_${status[1]}` : null;
}

function statusError(response: Response, hadSession: boolean): ProviderCallError {
  const http = response.status;
  if (http === 404 && hadSession) return fail("session_expired", { transient: true, notExecuted: true, http });
  if (http === 401) return fail("unauthorized", { transient: false, notExecuted: true, http });
  if (http === 403) return fail("forbidden", { transient: false, notExecuted: true, http });
  if (http === 429) {
    const retry = Number(response.headers.get("Retry-After"));
    return fail("rate_limited", {
      transient: true, notExecuted: true, http,
      retryAfterSeconds: Number.isFinite(retry) && retry >= 0 ? Math.min(Math.round(retry), 3600) : null,
    });
  }
  if (http === 400 || http === 405 || http === 406 || http === 415) {
    return fail("http_refused", { transient: false, notExecuted: true, http });
  }
  if (http === 408 || http >= 500) return fail("http_unavailable", { transient: true, http });
  return fail("http_status", { transient: false, http });
}

function asCallError(error: unknown, signal: AbortSignal): ProviderCallError {
  if (error instanceof ProviderCallError) return error;
  if (signal.aborted) return fail("timeout", { transient: true });
  return fail("bad_response", { transient: false });
}

function parseJson(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    throw fail("bad_json", { transient: false });
  }
}

/** The answer to request `id` in a JSON body (one message, or a batch). */
function pickResponse(body: unknown, id: number): RpcMessage {
  const messages = Array.isArray(body) ? body : [body];
  for (const message of messages) {
    if (isResponseTo(message, id)) return message;
  }
  throw fail("no_response", { transient: false });
}

function isResponseTo(message: unknown, id: number): message is RpcMessage {
  return isObject(message) && message.jsonrpc === "2.0" && message.id === id && message.method === undefined &&
    ("result" in message || "error" in message);
}

/** Combines the caller's signal with this call's own time limit. */
function withDeadline(outer: AbortSignal | undefined, ms: number): { signal: AbortSignal; done(): void } {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(new Error("MCP call timed out")), ms);
  const onAbort = () => controller.abort(outer?.reason ?? new Error("aborted"));
  if (outer?.aborted) onAbort();
  else outer?.addEventListener("abort", onAbort, { once: true });
  return {
    signal: controller.signal,
    done() {
      clearTimeout(timer);
      outer?.removeEventListener("abort", onAbort);
    },
  };
}

/** Reads the body in chunks, stopping at the byte limit or when the signal aborts. */
async function* chunks(response: Response, maxBytes: number, signal: AbortSignal): AsyncGenerator<string> {
  if (!response.body) return;
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  const aborted = new Promise<never>((_, reject) => {
    const stop = () => reject(fail("timeout", { transient: true }));
    if (signal.aborted) stop();
    else signal.addEventListener("abort", stop, { once: true });
  });
  aborted.catch(() => {});
  let total = 0;
  try {
    while (true) {
      const { done, value } = await Promise.race([reader.read(), aborted]);
      if (done) break;
      total += value.byteLength;
      if (total > maxBytes) throw fail("response_too_large", { transient: false });
      yield decoder.decode(value, { stream: true });
    }
    const rest = decoder.decode();
    if (rest) yield rest;
  } finally {
    await reader.cancel().catch(() => {});
  }
}

async function readText(response: Response, maxBytes: number, signal: AbortSignal): Promise<string> {
  let text = "";
  for await (const chunk of chunks(response, maxBytes, signal)) text += chunk;
  return text;
}

/**
 * Reads a server-sent event stream until the answer to request `id` arrives. Each `message` event's
 * data is one JSON-RPC message (or a batch); notifications and the server's own requests are
 * skipped. A stream that ends without the answer is a transient failure whose outcome is unknown.
 */
async function readEventStream(response: Response, id: number, maxBytes: number, signal: AbortSignal): Promise<RpcMessage> {
  let buffer = "";
  let data: string[] = [];
  let event = "";
  const dispatch = (): RpcMessage | null => {
    const payload = data.join("\n");
    const type = event || "message";
    data = [];
    event = "";
    if (type !== "message" || payload.trim() === "") return null;
    let parsed: unknown;
    try {
      parsed = JSON.parse(payload);
    } catch {
      throw fail("bad_json", { transient: false });
    }
    for (const message of Array.isArray(parsed) ? parsed : [parsed]) {
      if (isResponseTo(message, id)) return message;
    }
    return null;
  };
  for await (const chunk of chunks(response, maxBytes, signal)) {
    buffer += chunk;
    let newline: number;
    while ((newline = buffer.search(/\r\n|\r|\n/)) !== -1) {
      // A lone CR at the very end may be the first half of CRLF: wait for the next chunk.
      if (buffer[newline] === "\r" && newline === buffer.length - 1) break;
      const line = buffer.slice(0, newline);
      buffer = buffer.slice(newline + (buffer.startsWith("\r\n", newline) ? 2 : 1));
      if (line === "") {
        const found = dispatch();
        if (found) return found;
        continue;
      }
      if (line.startsWith(":")) continue;
      const colon = line.indexOf(":");
      const field = colon === -1 ? line : line.slice(0, colon);
      let value = colon === -1 ? "" : line.slice(colon + 1);
      if (value.startsWith(" ")) value = value.slice(1);
      if (field === "data") data.push(value);
      else if (field === "event") event = value;
    }
  }
  if (data.length > 0) {
    const found = dispatch();
    if (found) return found;
  }
  throw fail("stream_ended", { transient: true });
}
