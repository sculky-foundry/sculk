import assert from "node:assert/strict";
import { mkdtemp, mkdir, readFile, symlink } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import test from "node:test";

import { jsonOutputInternals, writeJsonReport } from "../output/json.mjs";

test("Release Radar reports remain inside the bounded report root", async () => {
  const root = await mkdtemp(join(tmpdir(), "sculk-release-radar-output-"));
  const report = "build/reports/sculk/result.json";
  await writeJsonReport(root, report, { ok: true });
  assert.deepEqual(JSON.parse(await readFile(join(root, report), "utf8")), { ok: true });
  assert.throws(
    () => jsonOutputInternals.requireBuildReport(root, join(dirname(root), "outside.json")),
    /must remain under/
  );
});

test("Windows alternate-drive report paths cannot bypass containment", { skip: process.platform !== "win32" }, () => {
  const workspace = "C:\\Sculk";
  assert.throws(
    () => jsonOutputInternals.requireBuildReport(workspace, "D:\\outside\\report.json"),
    /must remain under/
  );
});

test("Release Radar refuses report paths through directory links", async t => {
  const root = await mkdtemp(join(tmpdir(), "sculk-release-radar-output-link-"));
  const outside = await mkdtemp(join(tmpdir(), "sculk-release-radar-output-target-"));
  const reports = join(root, "build", "reports");
  await mkdir(reports, { recursive: true });
  try {
    await symlink(outside, join(reports, "sculk"), process.platform === "win32" ? "junction" : "dir");
  } catch (error) {
    if (error?.code === "EPERM") {
      t.skip("directory links are unavailable on this host");
      return;
    }
    throw error;
  }
  await assert.rejects(
    () => writeJsonReport(root, "build/reports/sculk/result.json", { ok: true }),
    /contains a link/
  );
});
