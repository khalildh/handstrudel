// The only way an adapter may download from a provider link (docs/ai-songs.md 8.6). A result link
// comes from a third party and is treated as hostile.
import type { DownloadLimits } from "./types.ts";

const MAX_REDIRECTS = 2;
const IPV4 = /^\d{1,3}(\.\d{1,3}){3}$/;

export class UnsafeLinkError extends Error {
  constructor(reason: string) {
    super(`unsafe link: ${reason}`);
    this.name = "UnsafeLinkError";
  }
}

/** Throws unless the link is https, without credentials or port, on a listed host (or a subdomain of
 *  one; with `exact`, only the listed host itself). */
export function checkLink(link: string, allowedHosts: readonly string[], options: { exact?: boolean } = {}): URL {
  let url: URL;
  try {
    url = new URL(link);
  } catch {
    throw new UnsafeLinkError("not a URL");
  }
  if (url.protocol !== "https:") throw new UnsafeLinkError("not https");
  if (url.username || url.password) throw new UnsafeLinkError("credentials");
  if (url.port !== "") throw new UnsafeLinkError("port");
  const host = url.hostname.toLowerCase().replace(/\.$/, "");
  if (host.startsWith("[") || host.includes(":") || IPV4.test(host)) throw new UnsafeLinkError("IP literal");
  const allowed = allowedHosts.some((entry) => {
    const name = entry.toLowerCase().replace(/^\.+|\.$/g, "");
    return name.length > 0 && (host === name || (!options.exact && host.endsWith(`.${name}`)));
  });
  if (!allowed) throw new UnsafeLinkError("host not listed");
  return url;
}

/**
 * An API call of ours (for example an MCP request carrying the provider key) to exactly one
 * configured host: the URL passes `checkLink` with `exact`, and a redirect is refused rather than
 * followed, so our headers can never be sent anywhere else. The caller reads the body.
 */
export async function safeRequest(
  fetchImpl: typeof fetch,
  link: string,
  allowedHosts: readonly string[],
  init: RequestInit,
): Promise<Response> {
  const url = checkLink(link, allowedHosts, { exact: true });
  const response = await fetchImpl(url.toString(), { ...init, redirect: "manual" });
  if (response.type === "opaqueredirect" || (response.status >= 300 && response.status < 400)) {
    await response.body?.cancel().catch(() => {});
    throw new UnsafeLinkError("redirect refused");
  }
  return response;
}

/**
 * GETs a provider link with no request headers of ours, following at most two redirects that
 * each pass the same check, within the time-out, and stops reading at the byte limit.
 */
export async function safeDownload(
  fetchImpl: typeof fetch,
  link: string,
  allowedHosts: readonly string[],
  limits: DownloadLimits,
): Promise<Uint8Array> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(new Error("download timed out")), limits.timeoutMs);
  try {
    let url = checkLink(link, allowedHosts);
    for (let hop = 0; ; hop++) {
      const response = await fetchImpl(url.toString(), { method: "GET", redirect: "manual", signal: controller.signal });
      if (response.status >= 300 && response.status < 400) {
        await response.body?.cancel().catch(() => {});
        const location = response.headers.get("Location");
        if (!location) throw new Error(`download: redirect without a location (${response.status})`);
        if (hop >= MAX_REDIRECTS) throw new UnsafeLinkError("too many redirects");
        url = checkLink(new URL(location, url).toString(), allowedHosts);
        continue;
      }
      if (!response.ok) {
        await response.body?.cancel().catch(() => {});
        throw new Error(`download: HTTP ${response.status}`);
      }
      const declared = Number(response.headers.get("Content-Length"));
      if (Number.isFinite(declared) && declared > limits.maxBytes) {
        await response.body?.cancel().catch(() => {});
        throw new Error("download: over the size limit");
      }
      return await readCapped(response, limits.maxBytes, controller.signal);
    }
  } finally {
    clearTimeout(timer);
  }
}

async function readCapped(response: Response, maxBytes: number, signal: AbortSignal): Promise<Uint8Array> {
  if (!response.body) return new Uint8Array(0);
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  const aborted = new Promise<never>((_, reject) => {
    if (signal.aborted) reject(signal.reason);
    signal.addEventListener("abort", () => reject(signal.reason ?? new Error("download timed out")), { once: true });
  });
  aborted.catch(() => {});
  try {
    while (true) {
      const { done, value } = await Promise.race([reader.read(), aborted]);
      if (done) break;
      total += value.byteLength;
      if (total > maxBytes) throw new Error("download: over the size limit");
      chunks.push(value);
    }
  } catch (error) {
    await reader.cancel().catch(() => {});
    throw error;
  }
  const out = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    out.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return out;
}
