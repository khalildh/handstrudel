// Developer tool: asks an MCP server to describe itself, so whoever gets Suno MCP access can fill
// SUNO_MCP_BINDINGS (provider-suno.ts) from the server's own words (docs/ai-songs.md 6.8).
//
//   SUNO_MCP_URL=https://<host>/<path> SUNO_API_KEY=... node supabase/functions/_shared/ai-songs/tools/suno-mcp-inspect.ts
//   (or: deno run --allow-net --allow-env supabase/functions/_shared/ai-songs/tools/suno-mcp-inspect.ts)
//
// It runs `initialize` and `tools/list` only: it never calls a tool, so it spends no credits. It
// prints JSON: the negotiated protocol version, the server's name, capabilities and instructions,
// and every tool's name, title, description, input and output schema and annotations. The key is
// sent only as a Bearer token to the URL's exact host, never printed, and scrubbed from the output
// in case a server echoes it. Errors print a short code only.
//
// The sources of truth for the binding table are this output and Suno's own documentation and
// terms. Never a community or third-party "Suno MCP" server.
import { McpClient, type McpServerInfo, type McpTool } from "../mcp-client.ts";
import { ProviderCallError } from "../types.ts";

export type InspectReport = {
  endpointHost: string;
  protocolVersion: string;
  server: McpServerInfo["serverInfo"];
  capabilities: McpServerInfo["capabilities"];
  instructions: string | null;
  tools: McpTool[];
};

export async function inspectMcpServer(options: { url: string; token?: string; fetch: typeof fetch; timeoutMs?: number }):
  Promise<InspectReport> {
  const client = new McpClient({ fetch: options.fetch, url: options.url, token: options.token, timeoutMs: options.timeoutMs ?? 30_000 });
  try {
    const info = await client.connect();
    const tools = await client.listTools();
    return {
      endpointHost: new URL(options.url).hostname,
      protocolVersion: info.protocolVersion,
      server: info.serverInfo,
      capabilities: info.capabilities,
      instructions: info.instructions,
      tools: tools.map((t) => ({
        name: t.name, title: t.title, description: t.description, inputSchema: t.inputSchema,
        outputSchema: t.outputSchema, annotations: t.annotations,
      })),
    };
  } finally {
    await client.close();
  }
}

/** Pretty JSON with every occurrence of each secret replaced. */
export function formatReport(report: InspectReport, secrets: (string | undefined)[]): string {
  let text = JSON.stringify(report, null, 2);
  for (const secret of secrets) {
    if (secret && secret.length >= 4) text = text.split(secret).join("[redacted]");
  }
  return text;
}

/** A failure as one line that names no URL, body or key. */
export function describeFailure(error: unknown): string {
  if (error instanceof ProviderCallError) {
    return `inspect failed: ${error.code}${error.http ? ` (HTTP ${error.http})` : ""}${
      error.rpcCode !== null ? ` (JSON-RPC ${error.rpcCode})` : ""}`;
  }
  return "inspect failed: unexpected error";
}

type Runtime = { env(name: string): string | undefined; out(text: string): void; err(text: string): void; fail(): void };

export async function main(runtime: Runtime, fetchImpl: typeof fetch): Promise<void> {
  const url = runtime.env("SUNO_MCP_URL");
  const token = runtime.env("SUNO_API_KEY") || undefined;
  if (!url) {
    runtime.err("Set SUNO_MCP_URL (and SUNO_API_KEY) in the environment.");
    runtime.fail();
    return;
  }
  try {
    const report = await inspectMcpServer({ url, token, fetch: fetchImpl });
    runtime.out(formatReport(report, [token]));
  } catch (error) {
    runtime.err(describeFailure(error));
    runtime.fail();
  }
}

// Run directly (Deno sets import.meta.main; Node is detected from its argv).
const g = globalThis as unknown as {
  Deno?: { env: { get(name: string): string | undefined }; exit(code: number): void };
  process?: { argv: string[]; env: Record<string, string | undefined>; exitCode?: number };
};
const meta = import.meta as unknown as { main?: boolean; url: string };
const isMain = meta.main === true ||
  (g.process !== undefined && typeof g.process.argv?.[1] === "string" &&
    decodeURIComponent(new URL(meta.url).pathname) === g.process.argv[1]);
if (isMain) {
  await main({
    env: (name) => g.process ? g.process.env[name] : g.Deno?.env.get(name),
    out: (text) => console.log(text),
    err: (text) => console.error(text),
    fail: () => {
      if (g.process) g.process.exitCode = 1;
      else g.Deno?.exit(1);
    },
  }, (input, init) => fetch(input, init));
}
