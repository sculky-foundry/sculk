import assert from "node:assert/strict";
import test from "node:test";
import { resolveWithRetry } from "../../scripts/resolve-ci-dependencies.mjs";

const rateLimited = "Received status code 429 from server: Too Many Requests";

test("dependency resolution recovers from Maven throttling and a read timeout", async () => {
  const attempts = [
    { status: 1, output: rateLimited },
    { status: 1, output: "Read timed out" },
    { status: 0, output: "BUILD SUCCESSFUL" }
  ];
  const waits = [];
  assert.equal(await resolveWithRetry(() => attempts.shift(), delay => waits.push(delay)), 0);
  assert.deepEqual(waits, [15_000, 45_000]);
  assert.equal(attempts.length, 0);
});

test("persistent service failures stop after three attempts and return the final status", async () => {
  let attempts = 0;
  const status = await resolveWithRetry(() => ({
    status: ++attempts, output: "Server returned HTTP response code: 503"
  }), () => {});
  assert.equal(status, 3);
  assert.equal(attempts, 3);
});

test("verification, lock, authorisation and missing dependency errors fail immediately", async () => {
  for (const output of [
    "Dependency verification failed\n" + rateLimited,
    "Gradle distribution verification failed",
    "Dependency lock state mismatch",
    "Received status code 403 from server: Forbidden",
    "Could not find org.example:missing:1.0"
  ]) {
    assert.equal(await resolveWithRetry(() => ({ status: 1, output }), () => assert.fail(output)), 1);
  }
});
