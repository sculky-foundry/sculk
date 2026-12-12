import { createHash } from "node:crypto";

export class ReleaseRadarSourceError extends Error {
  constructor(kind, message, options = {}) {
    super(message, options);
    this.name = "ReleaseRadarSourceError";
    this.kind = kind;
  }
}

class StrictJsonParser {
  constructor(text) {
    this.text = text;
    this.index = 0;
  }

  parse() {
    const value = this.value();
    this.space();
    if (this.index !== this.text.length) {
      this.fail("trailing content");
    }
    return value;
  }

  value() {
    this.space();
    const character = this.text[this.index];
    if (character === "{") return this.object();
    if (character === "[") return this.array();
    if (character === '"') return this.string();
    if (character === "t") return this.literal("true", true);
    if (character === "f") return this.literal("false", false);
    if (character === "n") return this.literal("null", null);
    return this.number();
  }

  object() {
    const result = {};
    const keys = new Set();
    this.index += 1;
    this.space();
    if (this.text[this.index] === "}") {
      this.index += 1;
      return result;
    }
    while (true) {
      this.space();
      if (this.text[this.index] !== '"') this.fail("expected object key");
      const key = this.string();
      if (keys.has(key)) this.fail(`duplicate object key ${JSON.stringify(key)}`);
      keys.add(key);
      this.space();
      if (this.text[this.index] !== ":") this.fail("expected ':'");
      this.index += 1;
      Object.defineProperty(result, key, {
        value: this.value(),
        enumerable: true,
        configurable: true,
        writable: true
      });
      this.space();
      const separator = this.text[this.index];
      if (separator === "}") {
        this.index += 1;
        return result;
      }
      if (separator !== ",") this.fail("expected ',' or '}'");
      this.index += 1;
    }
  }

  array() {
    const result = [];
    this.index += 1;
    this.space();
    if (this.text[this.index] === "]") {
      this.index += 1;
      return result;
    }
    while (true) {
      result.push(this.value());
      this.space();
      const separator = this.text[this.index];
      if (separator === "]") {
        this.index += 1;
        return result;
      }
      if (separator !== ",") this.fail("expected ',' or ']'");
      this.index += 1;
    }
  }

  string() {
    const start = this.index;
    this.index += 1;
    let escaped = false;
    while (this.index < this.text.length) {
      const character = this.text[this.index];
      this.index += 1;
      if (escaped) {
        escaped = false;
      } else if (character === "\\") {
        escaped = true;
      } else if (character === '"') {
        try {
          return JSON.parse(this.text.slice(start, this.index));
        } catch (error) {
          throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Malformed JSON string at offset ${start}`, { cause: error });
        }
      } else if (character.charCodeAt(0) < 0x20) {
        this.fail("unescaped control character");
      }
    }
    this.fail("unterminated string");
  }

  literal(token, value) {
    if (!this.text.startsWith(token, this.index)) this.fail(`expected ${token}`);
    this.index += token.length;
    return value;
  }

  number() {
    const match = /^-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?/.exec(this.text.slice(this.index));
    if (!match) this.fail("expected JSON value");
    this.index += match[0].length;
    const value = Number(match[0]);
    if (!Number.isFinite(value)) this.fail("non-finite number");
    return value;
  }

  space() {
    while (/\s/.test(this.text[this.index] ?? "")) this.index += 1;
  }

  fail(message) {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Malformed JSON at offset ${this.index}: ${message}`);
  }
}

export function parseJsonStrict(text) {
  if (typeof text !== "string") {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", "JSON input must be text");
  }
  return new StrictJsonParser(text).parse();
}

function validateUrl(value, allowedOrigins) {
  let url;
  try {
    url = new URL(value);
  } catch (error) {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Invalid upstream URL: ${value}`, { cause: error });
  }
  if (url.protocol !== "https:") {
    throw new ReleaseRadarSourceError("INTEGRITY_FAILURE", `Release Radar refuses non-HTTPS URL: ${url.href}`);
  }
  if (!allowedOrigins.has(url.origin)) {
    throw new ReleaseRadarSourceError("INTEGRITY_FAILURE", `Release Radar origin is not allowlisted: ${url.origin}`);
  }
  if (url.username || url.password) {
    throw new ReleaseRadarSourceError("INTEGRITY_FAILURE", `Release Radar refuses credential-bearing URL: ${url.origin}`);
  }
  return url;
}

async function boundedBody(response, maximumResponseBytes) {
  const declared = Number(response.headers?.get?.("content-length"));
  if (Number.isFinite(declared) && declared > maximumResponseBytes) {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Upstream response exceeds ${maximumResponseBytes} bytes`);
  }
  if (!response.body?.getReader) {
    const bytes = new Uint8Array(await response.arrayBuffer());
    if (bytes.byteLength > maximumResponseBytes) {
      throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Upstream response exceeds ${maximumResponseBytes} bytes`);
    }
    return bytes;
  }
  const reader = response.body.getReader();
  const chunks = [];
  let size = 0;
  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    size += value.byteLength;
    if (size > maximumResponseBytes) {
      await reader.cancel();
      throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Upstream response exceeds ${maximumResponseBytes} bytes`);
    }
    chunks.push(value);
  }
  const bytes = new Uint8Array(size);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return bytes;
}

function transportFailureKind(error) {
  for (let current = error; current; current = current.cause) {
    const code = typeof current.code === "string" ? current.code.toUpperCase() : "";
    if (code.includes("CERT")
      || code.startsWith("ERR_TLS_CERT_")
      || code === "DEPTH_ZERO_SELF_SIGNED_CERT"
      || code === "SELF_SIGNED_CERT_IN_CHAIN"
      || code === "UNABLE_TO_VERIFY_LEAF_SIGNATURE") {
      return "INTEGRITY_FAILURE";
    }
    const message = typeof current.message === "string" ? current.message : "";
    if (/self[- ]signed certificate|certificate (?:has )?expired|unable to verify.*certificate/i.test(message)) {
      return "INTEGRITY_FAILURE";
    }
  }
  return "NETWORK_UNAVAILABLE";
}

export function createNetworkClient(policy, options = {}) {
  const fetchImpl = options.fetchImpl ?? globalThis.fetch;
  if (typeof fetchImpl !== "function") {
    throw new Error("Release Radar requires a Node.js runtime with fetch support");
  }
  const allowedOrigins = new Set(policy.allowedOrigins);
  const timeoutMilliseconds = policy.timeoutMilliseconds;
  const maximumResponseBytes = policy.maximumResponseBytes;
  const maximumRedirects = policy.maximumRedirects;

  async function request(input, requestOptions = {}) {
    let url = validateUrl(input, allowedOrigins);
    const redirects = [];
    for (let redirectCount = 0; redirectCount <= maximumRedirects; redirectCount += 1) {
      const controller = new AbortController();
      let timedOut = false;
      const timeout = setTimeout(() => {
        timedOut = true;
        controller.abort();
      }, timeoutMilliseconds);
      try {
        const response = await fetchImpl(url, {
          method: "GET",
          redirect: "manual",
          signal: controller.signal,
          headers: {
            accept: requestOptions.accept ?? "application/json",
            "user-agent": "Sculk-Release-Radar/1.0.0"
          }
        });

        if ([301, 302, 303, 307, 308].includes(response.status)) {
          const location = response.headers.get("location");
          if (!location) {
            throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Redirect from ${url.href} has no Location header`);
          }
          if (redirectCount === maximumRedirects) {
            throw new ReleaseRadarSourceError("INTEGRITY_FAILURE", `Upstream exceeded ${maximumRedirects} redirects`);
          }
          const target = validateUrl(new URL(location, url).href, allowedOrigins);
          redirects.push({ from: url.href, to: target.href, status: response.status });
          url = target;
          continue;
        }

        if (!response.ok) {
          const kind = response.status >= 500 || response.status === 408 || response.status === 429
            ? "NETWORK_UNAVAILABLE"
            : "SCHEMA_FAILURE";
          throw new ReleaseRadarSourceError(kind, `Upstream returned HTTP ${response.status} for ${url.href}`);
        }
        const bytes = await boundedBody(response, requestOptions.maximumResponseBytes ?? maximumResponseBytes);
        const digest = createHash("sha256").update(bytes).digest("hex");
        return { bytes, digest, url: url.href, redirects, headers: response.headers };
      } catch (error) {
        if (error instanceof ReleaseRadarSourceError) throw error;
        const kind = transportFailureKind(error);
        const detail = timedOut || error?.name === "AbortError"
          ? `timed out after ${timeoutMilliseconds} ms`
          : error?.message ?? String(error);
        throw new ReleaseRadarSourceError(kind, `Upstream request failed for ${url.origin}: ${detail}`, { cause: error });
      } finally {
        clearTimeout(timeout);
        controller.abort();
      }
    }
    throw new ReleaseRadarSourceError("INTEGRITY_FAILURE", "Unreachable redirect state");
  }

  return Object.freeze({
    async bytes(url, optionsForRequest = {}) {
      return request(url, { accept: "application/octet-stream", ...optionsForRequest });
    },
    async text(url, optionsForRequest = {}) {
      const response = await request(url, { accept: "text/plain, application/xml, application/json", ...optionsForRequest });
      try {
        return { ...response, value: new TextDecoder("utf-8", { fatal: true }).decode(response.bytes) };
      } catch (error) {
        throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Upstream text is not valid UTF-8: ${url}`, { cause: error });
      }
    },
    async json(url, optionsForRequest = {}) {
      const response = await request(url, { accept: "application/json", ...optionsForRequest });
      let text;
      try {
        text = new TextDecoder("utf-8", { fatal: true }).decode(response.bytes);
      } catch (error) {
        throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Upstream JSON is not valid UTF-8: ${url}`, { cause: error });
      }
      return { ...response, value: parseJsonStrict(text) };
    },
    verifyDigest(bytes, algorithm, expected) {
      const normalized = expected.toLowerCase();
      const actual = createHash(algorithm).update(bytes).digest("hex");
      if (actual !== normalized) {
        throw new ReleaseRadarSourceError("INTEGRITY_FAILURE", `${algorithm.toUpperCase()} mismatch: expected ${normalized}, actual ${actual}`);
      }
      return actual;
    }
  });
}

export function requireUniqueRecords(records, keyFunction, description) {
  const byKey = new Map();
  for (const record of records) {
    const key = keyFunction(record);
    if (byKey.has(key)) {
      const prior = JSON.stringify(byKey.get(key));
      const current = JSON.stringify(record);
      const qualifier = prior === current ? "duplicate" : "conflicting";
      throw new ReleaseRadarSourceError("UPSTREAM_AMBIGUITY", `${description} contains ${qualifier} record ${key}`);
    }
    byKey.set(key, record);
  }
  return byKey;
}

export const networkInternals = Object.freeze({ transportFailureKind });
