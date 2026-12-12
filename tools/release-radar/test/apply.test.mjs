import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { mkdtemp, mkdir, readdir, readFile, rename, rm, symlink, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";

import { MutationPlan, executeMutationPlan } from "../apply.mjs";

async function workspace() {
  const root = await mkdtemp(join(tmpdir(), "sculk-release-radar-"));
  await mkdir(join(root, "config"));
  await writeFile(join(root, "config", "version.txt"), "version=1\n", "utf8");
  return root;
}

test("dry mode plans a change and causes zero tracked changes", async () => {
  const root = await workspace();
  const plan = new MutationPlan(root, ["config/*.txt"]);
  plan.replace("config/version.txt", "version=1", "version=2", "fixture update");
  const result = await executeMutationPlan(plan, "dry-run");
  assert.deepEqual(result.changedFiles, ["config/version.txt"]);
  assert.equal(await readFile(join(root, "config", "version.txt"), "utf8"), "version=1\n");
});

test("apply touches only allowlisted files", async () => {
  const root = await workspace();
  const plan = new MutationPlan(root, ["config/*.txt"]);
  plan.replace("config/version.txt", "version=1", "version=2", "fixture update");
  const result = await executeMutationPlan(plan, "apply");
  assert.deepEqual(result.changedFiles, ["config/version.txt"]);
  assert.equal(await readFile(join(root, "config", "version.txt"), "utf8"), "version=2\n");
  assert.throws(() => plan.replace("outside.json", "a", "b", "forbidden"), /non-allowlisted/);
});

test("second apply is idempotent when repository discovery sees the updated value", async () => {
  const root = await workspace();
  const first = new MutationPlan(root, ["config/*.txt"]);
  first.replace("config/version.txt", "version=1", "version=2", "fixture update");
  await executeMutationPlan(first, "apply");
  const second = new MutationPlan(root, ["config/*.txt"]);
  const current = await readFile(join(root, "config", "version.txt"), "utf8");
  if (current.includes("version=1")) second.replace("config/version.txt", "version=1", "version=2", "fixture update");
  const result = await executeMutationPlan(second, "apply");
  assert.deepEqual(result.changedFiles, []);
  assert.equal(current, "version=2\n");
});

test("conflicting expected content fails before any file is changed", async () => {
  const root = await workspace();
  const plan = new MutationPlan(root, ["config/*.txt"]);
  plan.replace("config/version.txt", "missing", "version=2", "invalid fixture");
  await assert.rejects(() => executeMutationPlan(plan, "apply"), /expected 1 occurrence/);
  assert.equal(await readFile(join(root, "config", "version.txt"), "utf8"), "version=1\n");
});

test("a partial staged write leaves its target intact and rolls back earlier replacements", async t => {
  const root = await workspace();
  t.after(() => rm(root, { recursive: true }));
  const second = join(root, "config", "z.txt");
  await writeFile(second, "original");
  const plan = new MutationPlan(root, ["config/*.txt"]);
  plan.replace("config/version.txt", "version=1", "version=2", "first");
  plan.replace("config/z.txt", "original", "replacement", "second");

  await assert.rejects(() => executeMutationPlan(plan, "apply", async (handle, bytes, path) => {
    if (path === "config/z.txt") {
      await handle.write(bytes.subarray(0, 2));
      throw new Error("injected partial write");
    }
    await handle.writeFile(bytes);
  }), /injected partial write/);

  assert.equal(await readFile(join(root, "config", "version.txt"), "utf8"), "version=1\n");
  assert.equal(await readFile(second, "utf8"), "original");
  assert.deepEqual((await readdir(join(root, "config"))).sort(), ["version.txt", "z.txt"]);
});

test("terminating apply mid-write leaves complete target files", { timeout: 10000 }, async t => {
  const root = await workspace();
  const second = join(root, "config", "z.txt");
  await writeFile(second, "original");
  const childCode = `
    import { MutationPlan, executeMutationPlan } from ${JSON.stringify(new URL("../apply.mjs", import.meta.url).href)};
    const plan = new MutationPlan(process.argv[1], ["config/*.txt"]);
    plan.replace("config/version.txt", "version=1", "version=2", "first");
    plan.replace("config/z.txt", "original", "replacement", "second");
    await executeMutationPlan(plan, "apply", async (handle, bytes, path) => {
      if (path === "config/z.txt") {
        await handle.write(bytes.subarray(0, 2));
        process.send("partial-write");
        await new Promise(() => setInterval(() => {}, 1000));
      }
      await handle.writeFile(bytes);
    });
  `;
  const child = spawn(process.execPath, ["--input-type=module", "-e", childCode, root], {
    stdio: ["ignore", "ignore", "inherit", "ipc"]
  });
  const exited = once(child, "exit");
  t.after(async () => {
    child.kill("SIGKILL");
    await exited;
    await rm(root, { recursive: true });
  });
  const phase = await Promise.race([
    once(child, "message").then(([message]) => message),
    exited.then(() => "exited before staging")
  ]);
  assert.equal(phase, "partial-write");
  assert.equal(child.kill("SIGKILL"), true);
  await exited;

  assert.equal(await readFile(join(root, "config", "version.txt"), "utf8"), "version=2\n");
  assert.equal(await readFile(second, "utf8"), "original");
  const staged = (await readdir(join(root, "config"))).filter(name => /^\.sculk-radar-.*\.tmp$/u.test(name));
  assert.equal(staged.length, 1);
  assert.equal(await readFile(join(root, "config", staged[0]), "utf8"), "re");
});

test("an edit made during staging survives the failed replacement", async t => {
  const root = await workspace();
  t.after(() => rm(root, { recursive: true }));
  const target = join(root, "config", "version.txt");
  const plan = new MutationPlan(root, ["config/*.txt"]);
  plan.replace("config/version.txt", "version=1", "version=2", "fixture");

  await assert.rejects(() => executeMutationPlan(plan, "apply", async (handle, bytes) => {
    await handle.writeFile(bytes);
    await writeFile(target, "external edit\n");
  }), /source changed before replacement/);

  assert.equal(await readFile(target, "utf8"), "external edit\n");
  assert.deepEqual(await readdir(join(root, "config")), ["version.txt"]);
});

test("a directory link cannot redirect publication or staging cleanup", async t => {
  const root = await workspace();
  const outside = await mkdtemp(join(tmpdir(), "sculk-radar-link-target-"));
  t.after(async () => {
    await rm(root, { recursive: true });
    await rm(outside, { recursive: true });
  });
  const linkPath = join(root, "linked");
  await writeFile(join(outside, "version.txt"), "version=1\n");
  try {
    await symlink(outside, linkPath, process.platform === "win32" ? "junction" : "dir");
  } catch (error) {
    if (!["EPERM", "EACCES", "ENOSYS"].includes(error.code)) throw error;
    t.skip("directory links unavailable");
    return;
  }
  const linkedPlan = new MutationPlan(root, ["linked/*.txt"]);
  linkedPlan.replace("linked/version.txt", "version=1", "version=2", "fixture");
  await assert.rejects(() => executeMutationPlan(linkedPlan, "apply"), /refuses linked path/);

  const plan = new MutationPlan(root, ["config/*.txt"]);
  plan.replace("config/version.txt", "version=1", "version=2", "fixture");
  const directory = join(root, "config");
  const moved = join(root, "original");
  await assert.rejects(() => executeMutationPlan(plan, "apply", async (handle, bytes) => {
    await handle.writeFile(bytes);
    await handle.close();
    await rename(directory, moved);
    await symlink(outside, directory, process.platform === "win32" ? "junction" : "dir");
  }), /refuses linked path/);
  assert.equal(await readFile(join(outside, "version.txt"), "utf8"), "version=1\n");
  assert.equal(await readFile(join(moved, "version.txt"), "utf8"), "version=1\n");
});

test("Windows replacement fails cleanly when a reader denies delete sharing", {
  skip: process.platform !== "win32",
  timeout: 15000
}, async t => {
  const root = await workspace();
  const target = join(root, "config", "version.txt");
  const child = spawn("powershell.exe", ["-NoProfile", "-NonInteractive", "-Command",
    "$ErrorActionPreference = 'Stop'; " +
    "$file = [IO.File]::Open($env:SCULK_LOCK_FIXTURE, 'Open', 'Read', 'Read'); " +
    "try { [Console]::WriteLine('locked'); Start-Sleep -Seconds 30 } finally { $file.Dispose() }"
  ], { env: { ...process.env, SCULK_LOCK_FIXTURE: target }, stdio: ["ignore", "pipe", "inherit"] });
  const exited = once(child, "exit");
  t.after(async () => {
    child.kill();
    await exited;
    await rm(root, { recursive: true });
  });
  const ready = await Promise.race([
    once(child.stdout, "data").then(([bytes]) => bytes.toString().trim()),
    exited.then(() => "exited before lock")
  ]);
  assert.equal(ready, "locked");
  const plan = new MutationPlan(root, ["config/*.txt"]);
  plan.replace("config/version.txt", "version=1", "version=2", "fixture");

  await assert.rejects(() => executeMutationPlan(plan, "apply"), error =>
    error.syscall === "rename" && ["EPERM", "EACCES", "EBUSY"].includes(error.code));

  assert.equal(await readFile(target, "utf8"), "version=1\n");
  assert.deepEqual(await readdir(join(root, "config")), ["version.txt"]);
});
