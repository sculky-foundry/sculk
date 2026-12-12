import assert from "node:assert/strict";
import test from "node:test";

import { createNetworkClient, parseJsonStrict, ReleaseRadarSourceError, requireUniqueRecords } from "../network.mjs";

function policy(overrides = {}) {
  return {
    allowedOrigins: ["https://official.test"],
    timeoutMilliseconds: 25,
    maximumResponseBytes: 1024,
    maximumRedirects: 2,
    ...overrides
  };
}

test("strict JSON rejects malformed input and duplicate keys", () => {
  assert.throws(() => parseJsonStrict('{"a":1,}'), error => error.kind === "SCHEMA_FAILURE");
  assert.throws(() => parseJsonStrict('{"a":1,"a":2}'), error => error.kind === "SCHEMA_FAILURE" && /duplicate/.test(error.message));
  assert.deepEqual(parseJsonStrict('{"a":[true,false,null,-1.25e2]}'), { a: [true, false, null, -125] });
  const protectedObject = parseJsonStrict('{"__proto__":{"polluted":true}}');
  assert.equal(Object.hasOwn(protectedObject, "__proto__"), true);
  assert.equal({}.polluted, undefined);
});

test("conflicting upstream records are rejected", () => {
  assert.throws(
    () => requireUniqueRecords([{ id: "x", value: 1 }, { id: "x", value: 2 }], item => item.id, "fixture"),
    error => error.kind === "UPSTREAM_AMBIGUITY" && /conflicting/.test(error.message)
  );
});

test("HTTPS and every redirect hop are origin validated", async () => {
  const requests = [];
  const client = createNetworkClient(policy(), {
    fetchImpl: async url => {
      requests.push(url.href);
      if (url.pathname === "/start") return new Response(null, { status: 302, headers: { location: "https://official.test/final" } });
      return new Response('{"ok":true}', { status: 200, headers: { "content-type": "application/json" } });
    }
  });
  const response = await client.json("https://official.test/start");
  assert.deepEqual(response.value, { ok: true });
  assert.deepEqual(requests, ["https://official.test/start", "https://official.test/final"]);
  await assert.rejects(() => client.json("http://official.test/start"), error => error.kind === "INTEGRITY_FAILURE");
});

test("redirect to a non-allowlisted origin is rejected", async () => {
  const client = createNetworkClient(policy(), {
    fetchImpl: async () => new Response(null, { status: 302, headers: { location: "https://evil.test/data" } })
  });
  await assert.rejects(() => client.json("https://official.test/start"), error => error.kind === "INTEGRITY_FAILURE");
});

test("timeout is classified as network unavailable", async () => {
  const client = createNetworkClient(policy({ timeoutMilliseconds: 5 }), {
    fetchImpl: async (_url, options) => new Promise((_resolve, reject) => {
      options.signal.addEventListener("abort", () => reject(new DOMException("aborted", "AbortError")), { once: true });
    })
  });
  await assert.rejects(() => client.json("https://official.test/slow"), error => error.kind === "NETWORK_UNAVAILABLE" && /timed out/.test(error.message));
});

test("timeout remains active while the response body is read", async () => {
  const client = createNetworkClient(policy({ timeoutMilliseconds: 5 }), {
    fetchImpl: async (_url, options) => new Response(new ReadableStream({
      start(controller) {
        options.signal.addEventListener("abort", () => controller.error(new DOMException("aborted", "AbortError")), { once: true });
      }
    }), { status: 200 })
  });
  await assert.rejects(() => client.text("https://official.test/slow-body"), error => error.kind === "NETWORK_UNAVAILABLE" && /timed out/.test(error.message));
});

test("TLS certificate failures are integrity failures", async () => {
  const client = createNetworkClient(policy(), {
    fetchImpl: async () => {
      const cause = new Error("certificate has expired");
      cause.code = "CERT_HAS_EXPIRED";
      throw new TypeError("fetch failed", { cause });
    }
  });
  await assert.rejects(() => client.text("https://official.test/tls"), error => error.kind === "INTEGRITY_FAILURE");
});

test("invalid UTF-8 text is a schema failure", async () => {
  const client = createNetworkClient(policy(), {
    fetchImpl: async () => new Response(Uint8Array.from([0xc3, 0x28]), { status: 200 })
  });
  await assert.rejects(() => client.text("https://official.test/text"), error => error.kind === "SCHEMA_FAILURE" && /UTF-8/.test(error.message));
});

test("oversized response is rejected before parsing", async () => {
  const client = createNetworkClient(policy({ maximumResponseBytes: 4 }), {
    fetchImpl: async () => new Response("12345", { status: 200, headers: { "content-length": "5" } })
  });
  await assert.rejects(() => client.text("https://official.test/large"), error => error.kind === "SCHEMA_FAILURE" && /exceeds/.test(error.message));
});

for (const [description, responseOptions, expectedKind] of [
  ["oversized headers", { status: 200, headers: { "content-length": "2048" } }, "SCHEMA_FAILURE"],
  ["HTTP errors", { status: 503 }, "NETWORK_UNAVAILABLE"],
  ["rejected redirects", { status: 302, headers: { location: "https://evil.test/data" } }, "INTEGRITY_FAILURE"]
]) {
  test(`unconsumed response transfers are cancelled after ${description}`, async () => {
    let signal;
    const client = createNetworkClient(policy(), {
      fetchImpl: async (_url, options) => {
        signal = options.signal;
        return new Response("unconsumed body", responseOptions);
      }
    });

    await assert.rejects(() => client.text("https://official.test/data"), error => error.kind === expectedKind);

    assert.equal(signal.aborted, true);
  });
}

test("redirect response transfers are cancelled before the next request", async () => {
  let previousSignal;
  const client = createNetworkClient(policy(), {
    fetchImpl: async (url, options) => {
      if (url.pathname === "/start") {
        previousSignal = options.signal;
        return new Response("redirect body", { status: 302, headers: { location: "/final" } });
      }
      assert.equal(previousSignal.aborted, true);
      return new Response("complete");
    }
  });

  assert.equal((await client.text("https://official.test/start")).value, "complete");
});

test("upstream server failure remains unavailable rather than current", async () => {
  const client = createNetworkClient(policy(), { fetchImpl: async () => new Response("failure", { status: 503 }) });
  await assert.rejects(() => client.json("https://official.test/outage"), error => error.kind === "NETWORK_UNAVAILABLE");
});

test("authoritative checksum mismatch is an integrity failure", () => {
  const client = createNetworkClient(policy(), { fetchImpl: async () => new Response("unused") });
  assert.throws(() => client.verifyDigest(Buffer.from("content"), "sha256", "0".repeat(64)), error => error.kind === "INTEGRITY_FAILURE");
});

test("ReleaseRadarSourceError preserves stable failure kind", () => {
  const error = new ReleaseRadarSourceError("SCHEMA_FAILURE", "bad fixture");
  assert.equal(error.kind, "SCHEMA_FAILURE");
  assert.equal(error.name, "ReleaseRadarSourceError");
});
