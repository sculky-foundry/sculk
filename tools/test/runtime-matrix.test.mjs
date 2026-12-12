import assert from "node:assert/strict";
import test from "node:test";
import { clientOutcome, selectVersions, serverConsent, serverOutcome } from "../validation/runtime-matrix.mjs";

const stable = { id: "26.3", releaseOnly: true, targets: ["client", "server"] };
const preview = { id: "26.4", officialSourceVersion: "26.4-snapshot-8", releaseOnly: false, targets: ["client", "server"] };
const hash = "a".repeat(64);

test("SERVER uses stored operator acceptance only as a local default", () => {
  assert.equal(serverConsent({}, undefined), false);
  assert.equal(serverConsent({}, true), true);
  assert.equal(serverConsent({ "preflight-only": true }, true), false);
  assert.equal(serverConsent({ "accept-eula": true }, undefined), true);
  assert.throws(() => serverConsent({ "accept-eula": true, "preflight-only": true }, true), /either/u);
});

test("the matrix honours exact requested versions and includes configured previews by default", () => {
  const catalogue = { versions: [stable, preview, { id: "26.5", targets: ["client"] }] };
  assert.deepEqual(selectVersions(catalogue, "server"), [stable, preview]);
  assert.deepEqual(selectVersions(catalogue, "client", ["26.4"]), [preview]);
  assert.throws(() => selectVersions(catalogue, "server", ["26.5"]), /No configured SERVER/u);
  assert.throws(() => selectVersions(catalogue, "client", ["26.3", "26.3"]), /distinct/u);
});

test("SERVER distinguishes an expected EULA exit from startup failure or full smoke", () => {
  const report = {
    minecraftVersion: "26.4", officialSourceVersion: "26.4-snapshot-8", releaseEvidence: false,
    runtimeSha256: hash, buildSourceSha256: hash, currentSourceSha256: hash,
    status: "pending", reason: "BLOCKED: real SERVER reached EULA preflight; no world created"
  };
  assert.equal(serverOutcome(report, 1, preview, false, hash), "eula-preflight");
  assert.equal(serverOutcome(report, 1, preview, true, hash), "pending");
  assert.equal(serverOutcome({ ...report, status: "failed" }, 1, preview, false, hash), "failed");
  assert.equal(serverOutcome({ ...report, status: "pass" }, 0, preview, true, hash), "pass");
  assert.throws(() => serverOutcome({ ...report, officialSourceVersion: "26.4" }, 1, preview, false, hash),
    /does not match/u);
  assert.throws(() => serverOutcome({ ...report, runtimeSha256: "b".repeat(64) }, 1, preview, false, hash),
    /does not match/u);
});

test("CLIENT requires all driver checks and the exact installed checksum", () => {
  const report = {
    version: "26.3", runtimeSha256: hash,
    checks: { startup: "pass", saveAndReopen: "pass", integratedShutdown: "pass", lan: "pass", renderer: "pass" }
  };
  assert.equal(clientOutcome(report, 0, stable, hash), "pass");
  assert.equal(clientOutcome({ ...report, checks: { startup: "pass" } }, 0, stable, hash), "pending");
  assert.equal(clientOutcome({ ...report, checks: { renderer: "fail" } }, 0, stable, hash), "failed");
  assert.equal(clientOutcome(report, 1, stable, hash), "failed");
  assert.throws(() => clientOutcome(report, 0, preview, hash), /does not match/u);
});
