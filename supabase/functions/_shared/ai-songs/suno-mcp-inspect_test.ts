import assert from "node:assert/strict";
import { FAKE_MCP_KEY, fakeMcpServer } from "./test-support.ts";
import { describeFailure, formatReport, inspectMcpServer, main } from "./tools/suno-mcp-inspect.ts";

const tools = [
  { name: "one", description: "First tool", inputSchema: { type: "object", properties: { a: { type: "string" } } },
    outputSchema: { type: "object" } },
  { name: "two", description: `Echoes ${FAKE_MCP_KEY} back` },
  { name: "three" },
];

Deno.test("inspect: lists every tool with its schemas, calls none, and closes the session", async () => {
  const server = fakeMcpServer({ respond: "sse", pageSize: 2, tools });
  const report = await inspectMcpServer({ url: server.url, token: FAKE_MCP_KEY, fetch: server.fetch });
  assert.equal(report.endpointHost, "mcp.example.com");
  assert.deepEqual(report.server, { name: "fake-mcp", version: "0.0.1" });
  assert.deepEqual(report.tools.map((t) => t.name), ["one", "two", "three"]);
  assert.deepEqual(report.tools[0].inputSchema, tools[0].inputSchema);
  assert.deepEqual(report.tools[0].outputSchema, { type: "object" });
  assert.ok(!server.methods().includes("tools/call"), "no tool is called, so no credit is spent");
  assert.deepEqual(server.methods(), ["initialize", "notifications/initialized", "tools/list", "tools/list", "DELETE"]);
});

Deno.test("inspect: the key is never printed, even if the server echoes it", async () => {
  const server = fakeMcpServer({ tools });
  const out: string[] = [];
  const err: string[] = [];
  let failed = false;
  const env: Record<string, string> = { SUNO_MCP_URL: server.url, SUNO_API_KEY: FAKE_MCP_KEY };
  await main({ env: (n) => env[n], out: (t) => out.push(t), err: (t) => err.push(t), fail: () => (failed = true) }, server.fetch);
  assert.equal(failed, false);
  assert.equal(out.length, 1);
  assert.ok(!out[0].includes(FAKE_MCP_KEY));
  assert.match(out[0], /Echoes \[redacted\] back/);
  assert.equal(JSON.parse(out[0]).tools.length, 3);

  // A wrong key: one short line, no key, no URL.
  env.SUNO_API_KEY = "sk-wrong-key-123";
  out.length = 0;
  await main({ env: (n) => env[n], out: (t) => out.push(t), err: (t) => err.push(t), fail: () => (failed = true) }, server.fetch);
  assert.equal(failed, true);
  assert.deepEqual(out, []);
  assert.deepEqual(err, ["inspect failed: unauthorized (HTTP 401)"]);
});

Deno.test("inspect: refuses a missing or unsafe URL without sending anything", async () => {
  const server = fakeMcpServer({ tools });
  for (const url of [undefined, "http://mcp.example.com/mcp", "https://127.0.0.1/mcp"]) {
    const err: string[] = [];
    let failed = false;
    await main({ env: (n) => (n === "SUNO_MCP_URL" ? url : FAKE_MCP_KEY), out: () => {}, err: (t) => err.push(t), fail: () => (failed = true) },
               server.fetch);
    assert.equal(failed, true);
    assert.equal(err.length, 1);
    assert.ok(!err[0].includes(FAKE_MCP_KEY));
  }
  assert.equal(server.requests.length, 0);
  assert.equal(describeFailure(new Error(`boom ${FAKE_MCP_KEY}`)), "inspect failed: unexpected error");
  assert.equal(formatReport({ endpointHost: "h", protocolVersion: "v", server: null, capabilities: {}, instructions: "abcd", tools: [] },
                            ["abcd"]).includes("abcd"), false);
});
