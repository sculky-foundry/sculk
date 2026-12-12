import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { mkdir, mkdtemp, readFile, realpath, rm, writeFile } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { createInterface } from "node:readline";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { clientEvents, observedClientChecks } from "../validation/client-driver.mjs";

const version = "26.3";
const active = "LOGICAL_SERVER_LANE_ACTIVE";
const stopped = "LOGICAL_SERVER_LANE_STOPPED";
const bootstrap = "CLIENT_RUNTIME_ACTIVE";
const ready = `[Sculk][INFO][${bootstrap}] component=client-runtime version=${version} target=client\n`;
const lane = code => `[Sculk][INFO][${code}] component=integrated-logical-server version=${version} target=client\n`;

test("CLIENT driver ignores other versions and leaves reopening pending for a different world", () => {
  const log = ready + lane(active) + lane(stopped);
  assert.deepEqual(clientEvents(log, "26.2"), []);
  const first = { events: clientEvents(log, version), world: "first" };
  const final = { events: clientEvents(log + lane(active) + lane(stopped), version), world: "other" };
  assert.equal(observedClientChecks(first, final).saveAndReopen, "pending");
  assert.equal(observedClientChecks(first, final).lan, "pending");
});

test("CLIENT driver records observed lifecycle after a save and observed reopen of the same world", {
  timeout: 15_000
}, async t => {
  const temporary = await realpath(os.tmpdir());
  const root = await mkdtemp(path.join(temporary, "sculk-client-driver-test-"));
  t.after(() => rm(root, { recursive: true }));
  const minecraft = path.join(root, "minecraft");
  const log = path.join(minecraft, "logs", "latest.log");
  const resultPath = path.join(root, "client-result.json");
  const request = path.join(root, "request.json");
  const runtimeSha256 = "a".repeat(64);
  await mkdir(path.dirname(log), { recursive: true });
  await writeFile(path.join(root, "workspace.json"), JSON.stringify({
    kind: "sculk-isolated-validation", version, officialSourceVersion: version, minecraftDirectory: minecraft
  }));
  await writeFile(request, JSON.stringify({
    version, officialSourceVersion: version, runtimeSha256, minecraftDirectory: minecraft, resultPath
  }));
  const child = spawn(process.execPath, [fileURLToPath(new URL("../validation/client-driver.mjs", import.meta.url)), request], {
    env: { ...process.env, SCULK_CLIENT_DRIVER_SECONDS: "9" },
    stdio: ["ignore", "pipe", "inherit"]
  });
  const exited = once(child, "exit");
  try {
    for await (const line of createInterface({ input: child.stdout })) {
      if (line.startsWith("CLIENT session instructions:")) {
        const world = path.join(minecraft, "saves", "smoke-test");
        await mkdir(world, { recursive: true });
        await writeFile(path.join(world, "level.dat"), "synthetic world");
        await writeFile(log, ready + lane(active) + lane(stopped));
      }
      if (line.startsWith("First integrated-server shutdown")) {
        await writeFile(log, ready + lane(active) + lane(stopped) + lane(active) + lane(stopped));
        await writeFile(path.join(root, "client-closed.txt"), "closed\r\n");
      }
    }
    const [code] = await exited;
    assert.equal(code, 0);
    const result = JSON.parse(await readFile(resultPath, "utf8"));
    assert.equal(result.runtimeSha256, runtimeSha256);
    assert.equal(result.keepWorkspace, false);
    assert.deepEqual(result.checks, {
      startup: "pass", saveAndReopen: "pass", integratedShutdown: "pass", lan: "pending", renderer: "pending"
    });
    assert.deepEqual((await readFile(path.join(root, "client-events.log"), "utf8")).trim().split("\n"),
      [bootstrap, active, stopped, active, stopped]);
  } finally {
    if (child.exitCode === null) {
      child.kill();
      await exited;
    }
  }
});
