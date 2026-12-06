import assert from "node:assert/strict";
import { errorHint, MCP_CLIENT_INFO, MCP_PROTOCOL_VERSIONS, McpClient, mcpEndpoint } from "./mcp-client.ts";
import { FAKE_MCP_KEY, type FakeMcpTool, fakeMcpServer, hangUntilAborted } from "./test-support.ts";
import { ProviderCallError } from "./types.ts";

const echo: FakeMcpTool = {
  name: "echo",
  description: "Echoes its text.",
  handler: (args) => ({
    content: [{ type: "text", text: String(args.text) }],
    structuredContent: { text: args.text },
  }),
};

const client = (server: ReturnType<typeof fakeMcpServer>, extra: Partial<ConstructorParameters<typeof McpClient>[0]> = {}) =>
  new McpClient({ fetch: server.fetch, url: server.url, token: FAKE_MCP_KEY, ...extra });

async function rejectsWith(work: Promise<unknown>, check: Partial<ProviderCallError>) {
  await assert.rejects(work, (error: unknown) => {
    assert.ok(error instanceof ProviderCallError, `a ProviderCallError, got ${String(error)}`);
    for (const [key, value] of Object.entries(check)) assert.deepEqual((error as unknown as Record<string, unknown>)[key], value, key);
    return true;
  });
}

for (const respond of ["json", "sse"] as const) {
  Deno.test(`mcp: initialize, initialized, session id and protocol header, then tools/call (${respond})`, async () => {
    const server = fakeMcpServer({ respond, tools: [echo] });
    const mcp = client(server);
    const info = await mcp.connect();
    assert.equal(info.protocolVersion, MCP_PROTOCOL_VERSIONS[0]);
    assert.deepEqual(info.serverInfo, { name: "fake-mcp", version: "0.0.1" });
    assert.equal(info.instructions, "A fake server for tests.");

    const result = await mcp.callTool("echo", { text: "hello" });
    assert.deepEqual(result, { content: [{ type: "text", text: "hello" }], structuredContent: { text: "hello" }, isError: false });

    assert.deepEqual(server.methods(), ["initialize", "notifications/initialized", "tools/call"]);
    const [init, initialized, call] = server.requests;
    assert.deepEqual(init.params, { protocolVersion: MCP_PROTOCOL_VERSIONS[0], capabilities: {}, clientInfo: { ...MCP_CLIENT_INFO } });
    assert.equal(init.params && (init.params.clientInfo as { name: string }).name, "handstrudel-ai-songs");
    assert.equal(init.headers["mcp-session-id"], undefined, "no session id before the server gives one");
    for (const r of [initialized, call]) {
      assert.equal(r.headers["mcp-session-id"], "session-1");
      assert.equal(r.headers["mcp-protocol-version"], MCP_PROTOCOL_VERSIONS[0]);
    }
    for (const r of server.requests) {
      assert.equal(r.headers["authorization"], `Bearer ${FAKE_MCP_KEY}`);
      assert.equal(r.headers["accept"], "application/json, text/event-stream");
      assert.equal(r.headers["content-type"], "application/json");
    }
  });
}

Deno.test("mcp: one session is reused across calls; close sends DELETE with it", async () => {
  const server = fakeMcpServer({ tools: [echo] });
  const mcp = client(server);
  await Promise.all([mcp.callTool("echo", { text: "a" }), mcp.callTool("echo", { text: "b" })]);
  await mcp.listTools();
  assert.equal(server.state.initializeCount, 1);
  await mcp.close();
  const last = server.requests[server.requests.length - 1];
  assert.equal(last.httpMethod, "DELETE");
  assert.equal(last.headers["mcp-session-id"], "session-1");
});

Deno.test("mcp: a server without sessions sends no session id", async () => {
  const server = fakeMcpServer({ sessionId: null, tools: [echo] });
  const mcp = client(server);
  await mcp.callTool("echo", { text: "x" });
  assert.ok(server.requests.every((r) => r.headers["mcp-session-id"] === undefined));
  await mcp.close();
  assert.ok(!server.requests.some((r) => r.httpMethod === "DELETE"), "nothing to close");
});

Deno.test("mcp: an older protocol version the client knows is accepted and used in the header", async () => {
  const server = fakeMcpServer({ protocolVersion: "2025-06-18", tools: [echo] });
  const mcp = client(server);
  assert.equal((await mcp.connect()).protocolVersion, "2025-06-18");
  await mcp.callTool("echo", { text: "x" });
  assert.equal(server.requests[2].headers["mcp-protocol-version"], "2025-06-18");
});

Deno.test("mcp: an unknown protocol version is refused, permanent, nothing executed", async () => {
  const server = fakeMcpServer({ protocolVersion: "1999-01-01", tools: [echo] });
  await rejectsWith(client(server).callTool("echo", {}), { code: "protocol_version", transient: false, notExecuted: true });
  assert.deepEqual(server.methods(), ["initialize"]);
});

Deno.test("mcp: tools/list follows nextCursor across pages", async () => {
  const tools = ["a", "b", "c", "d", "e"].map((name) => ({ name, description: `tool ${name}` }));
  for (const respond of ["json", "sse"] as const) {
    const server = fakeMcpServer({ respond, pageSize: 2, tools });
    const listed = await client(server).listTools();
    assert.deepEqual(listed.map((t) => t.name), ["a", "b", "c", "d", "e"]);
    assert.deepEqual(listed[0].inputSchema, { type: "object" });
    const lists = server.requests.filter((r) => r.method === "tools/list").map((r) => r.params);
    assert.deepEqual(lists, [{}, { cursor: "page-2" }, { cursor: "page-4" }]);
  }
});

Deno.test("mcp: a tool's own failure is a result with isError, not a throw", async () => {
  const server = fakeMcpServer({
    respond: "sse",
    tools: [{ name: "bad", handler: () => ({ isError: true, content: [{ type: "text", text: "nope" }] }) }],
  });
  const result = await client(server).callTool("bad", {});
  assert.equal(result.isError, true);
  assert.equal(result.structuredContent, null);
  assert.deepEqual(result.content, [{ type: "text", text: "nope" }]);
});

Deno.test("mcp: JSON-RPC errors carry their code; unknown tool / invalid params mean not executed", async () => {
  const server = fakeMcpServer({
    tools: [{ name: "boom", handler: () => {
      throw { rpc: { code: -32603, message: `internal ${FAKE_MCP_KEY}` } };
    } }],
  });
  const mcp = client(server);
  await rejectsWith(mcp.callTool("missing", {}), { code: "rpc_error", rpcCode: -32602, notExecuted: true, transient: false });
  await rejectsWith(mcp.callTool("boom", {}), { code: "rpc_error", rpcCode: -32603, notExecuted: false });
  await assert.rejects(mcp.callTool("boom", {}), (error: Error) => !error.message.includes(FAKE_MCP_KEY) && !error.message.includes("internal"));
});

Deno.test("mcp: a JSON-RPC error keeps only a word of a fixed vocabulary from its message", async () => {
  const server = fakeMcpServer({
    tools: [
      { name: "quota", handler: () => { throw { rpc: { code: -32000, message: `429 quota_exceeded for ${FAKE_MCP_KEY}` } }; } },
      { name: "status", handler: () => { throw { rpc: { code: -32000, message: "upstream said 402" } }; } },
      { name: "prose", handler: () => { throw { rpc: { code: -32000, message: "something else entirely" } }; } },
    ],
  });
  const mcp = client(server);
  await rejectsWith(mcp.callTool("quota", {}), { code: "rpc_error", detail: "quota_exceeded" });
  await rejectsWith(mcp.callTool("status", {}), { code: "rpc_error", detail: "status_402" });
  await rejectsWith(mcp.callTool("prose", {}), { code: "rpc_error", detail: null });
  assert.equal(errorHint("Error: invalid_grant"), "invalid_grant");
  assert.equal(errorHint("HTTP 1234"), null);
  assert.equal(errorHint(null), null);
});

Deno.test("mcp: an expired session (404) is re-initialized once and the request repeated", async () => {
  const server = fakeMcpServer({ tools: [echo] });
  const mcp = client(server);
  await mcp.callTool("echo", { text: "1" });
  server.expireSessions();
  const result = await mcp.callTool("echo", { text: "2" });
  assert.deepEqual(result.structuredContent, { text: "2" });
  assert.equal(server.state.initializeCount, 2);
  const calls = server.requests.filter((r) => r.method === "tools/call").map((r) => r.headers["mcp-session-id"]);
  assert.deepEqual(calls, ["session-1", "session-1", "session-2"]);
});

Deno.test("mcp: when re-opening an expired session fails, the request is known not to have run", async () => {
  const server = fakeMcpServer({ tools: [echo] });
  const mcp = client(server);
  await mcp.connect();
  server.expireSessions();
  server.state.failNextInitialize = () => new Response("", { status: 503 });
  await rejectsWith(mcp.callTool("echo", { text: "x" }), { code: "http_unavailable", http: 503, transient: true, notExecuted: true });
  assert.deepEqual(server.requests.filter((r) => r.method === "tools/call").length, 1);
});

Deno.test("mcp: HTTP statuses map to transient or permanent errors", async () => {
  const cases: [number, Record<string, string>, Partial<ProviderCallError>][] = [
    [401, {}, { code: "unauthorized", transient: false, notExecuted: true, http: 401 }],
    [403, {}, { code: "forbidden", transient: false, notExecuted: true }],
    [429, { "Retry-After": "12" }, { code: "rate_limited", transient: true, notExecuted: true, retryAfterSeconds: 12 }],
    [503, {}, { code: "http_unavailable", transient: true, notExecuted: false, http: 503 }],
    [500, {}, { code: "http_unavailable", transient: true, notExecuted: false }],
    [400, {}, { code: "http_refused", transient: false, notExecuted: true }],
    [418, {}, { code: "http_status", transient: false, notExecuted: false }],
  ];
  for (const [status, headers, check] of cases) {
    const server = fakeMcpServer({ tools: [echo] });
    const mcp = client(server);
    await mcp.connect();
    server.state.failNext = () => new Response("details", { status, headers });
    await rejectsWith(mcp.callTool("echo", { text: "x" }), check);
  }
  // A wrong key fails at initialize.
  const server = fakeMcpServer({ tools: [echo] });
  await rejectsWith(new McpClient({ fetch: server.fetch, url: server.url, token: "wrong" }).connect(), { code: "unauthorized" });
});

Deno.test("mcp: malformed answers are permanent errors", async () => {
  const bodies: [Response, string][] = [
    [new Response("{not json", { status: 200, headers: { "Content-Type": "application/json" } }), "bad_json"],
    [new Response("<html>", { status: 200, headers: { "Content-Type": "text/html" } }), "bad_content_type"],
    [new Response(JSON.stringify({ jsonrpc: "2.0", id: 999, result: {} }), { status: 200, headers: { "Content-Type": "application/json" } }), "no_response"],
  ];
  for (const [response, code] of bodies) {
    const server = fakeMcpServer({ tools: [echo] });
    const mcp = client(server);
    await mcp.connect();
    server.state.failNext = () => response;
    await rejectsWith(mcp.callTool("echo", {}), { code, transient: false });
  }
});

Deno.test("mcp: an event stream that ends without the answer is transient", async () => {
  const server = fakeMcpServer({ tools: [echo] });
  const mcp = client(server);
  await mcp.connect();
  server.state.failNext = () => new Response('data: {"jsonrpc":"2.0","method":"notifications/message"}\n\n',
                                             { status: 200, headers: { "Content-Type": "text/event-stream" } });
  await rejectsWith(mcp.callTool("echo", {}), { code: "stream_ended", transient: true, notExecuted: false });
});

Deno.test("mcp: an answer over the byte limit is refused", async () => {
  const server = fakeMcpServer({ tools: [{ name: "big", handler: () => ({ structuredContent: { blob: "x".repeat(5000) } }) }] });
  await rejectsWith(client(server, { maxResponseBytes: 1000 }).callTool("big", {}), { code: "response_too_large" });
});

Deno.test("mcp: a call that outlives its time limit is cut off as a transient timeout", async () => {
  const server = fakeMcpServer({ tools: [{ name: "slow", handler: (_args, signal) => hangUntilAborted(signal) }] });
  const mcp = client(server, { timeoutMs: 50 });
  const started = Date.now();
  await rejectsWith(mcp.callTool("slow", {}), { code: "timeout", transient: true, notExecuted: false });
  assert.ok(Date.now() - started < 2000);
});

Deno.test("mcp: a per-call time limit replaces the client's for that call only", async () => {
  const server = fakeMcpServer({
    tools: [{
      name: "slowish",
      handler: (_args, signal) => Promise.race([
        new Promise<{ structuredContent: Record<string, unknown> }>((resolve) => setTimeout(() => resolve({ structuredContent: { ok: true } }), 120)),
        hangUntilAborted(signal),
      ]),
    }],
  });
  const mcp = client(server, { timeoutMs: 50 });
  assert.deepEqual((await mcp.callTool("slowish", {}, undefined, 1_000)).structuredContent, { ok: true });
  await rejectsWith(mcp.callTool("slowish", {}), { code: "timeout" });
});

Deno.test("mcp: the caller's abort signal ends a call", async () => {
  const server = fakeMcpServer({ tools: [{ name: "slow", handler: (_args, signal) => hangUntilAborted(signal) }] });
  const mcp = client(server, { timeoutMs: 10_000 });
  await mcp.connect();
  const controller = new AbortController();
  setTimeout(() => controller.abort(new Error("step over")), 30);
  await rejectsWith(mcp.callTool("slow", {}, controller.signal), { code: "timeout", transient: true });
});

Deno.test("mcp: endpoints must be https on a plain host name; nothing is sent otherwise", async () => {
  for (const url of ["http://mcp.example.com/mcp", "https://user:pw@mcp.example.com/mcp", "https://mcp.example.com:8443/mcp",
                     "https://10.0.0.1/mcp", "https://[::1]/mcp", "https://mcp.example.com/mcp#frag", "not a url", "", undefined]) {
    assert.equal(mcpEndpoint(url), null, String(url));
    const server = fakeMcpServer();
    assert.throws(() => new McpClient({ fetch: server.fetch, url: url as string, token: FAKE_MCP_KEY }),
                  (error: unknown) => error instanceof ProviderCallError && error.code === "bad_endpoint" && error.notExecuted);
    assert.equal(server.requests.length, 0);
  }
  assert.equal(mcpEndpoint("https://mcp.example.com/v1/mcp?x=1")?.hostname, "mcp.example.com");
});

Deno.test("mcp: a redirect is refused, not followed, so the key never reaches another host", async () => {
  const server = fakeMcpServer({ tools: [echo] });
  const mcp = client(server);
  await mcp.connect();
  server.state.failNext = () => new Response(null, { status: 307, headers: { Location: "https://evil.example.net/mcp" } });
  await rejectsWith(mcp.callTool("echo", {}), { code: "redirect_refused", transient: false });
  assert.ok(server.requests.every((r) => new URL(r.url).hostname === "mcp.example.com"));
});

Deno.test("mcp: the key is never logged or put in an error", async () => {
  const printed: string[] = [];
  const original = { log: console.log, error: console.error, warn: console.warn, info: console.info, debug: console.debug };
  for (const name of Object.keys(original) as (keyof typeof original)[]) {
    console[name] = (...args: unknown[]) => printed.push(args.map(String).join(" "));
  }
  const errors: string[] = [];
  try {
    const server = fakeMcpServer({ respond: "sse", tools: [echo, { name: "slow", handler: (_a, s) => hangUntilAborted(s) }] });
    const mcp = client(server, { timeoutMs: 30 });
    await mcp.callTool("echo", { text: "x" });
    for (const work of [() => mcp.callTool("slow", {}), () => mcp.callTool("missing", {}),
                        () => new McpClient({ fetch: server.fetch, url: server.url, token: `${FAKE_MCP_KEY}-wrong` }).connect()]) {
      await work().catch((error: Error) => errors.push(`${error.name} ${error.message} ${error.stack ?? ""} ${JSON.stringify(error)}`));
    }
    await mcp.close();
  } finally {
    Object.assign(console, original);
  }
  assert.equal(errors.length, 3);
  assert.deepEqual(printed, []);
  for (const text of errors) assert.ok(!text.includes(FAKE_MCP_KEY), text);
});
