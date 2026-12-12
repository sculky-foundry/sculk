import assert from "node:assert/strict";
import { mkdtemp, mkdir, writeFile, readFile, readdir, rm } from "node:fs/promises";
import os from "node:os";
import { createHash } from "node:crypto";
import path from "node:path";
import test from "node:test";
import { prepareEnvironment } from "../validation/prepare-environment.mjs";

test("validation environments isolate both targets and select exact source versions", async () => {
  const root = await mkdtemp(path.join(os.tmpdir(), "sculk-lab-fixture-"));
  try {
    const repository = path.join(root, "source tree");
    const base = path.join(root, "labs with spaces");
    await mkdir(path.join(repository, "manifests"), { recursive: true });
    await mkdir(base);
    await writeFile(path.join(repository, "manifests/supported-versions.json"), JSON.stringify({ versions: [
      { id: "26.3", releaseOnly: true, installerStatus: "recommended", targets: ["client", "server"] },
      { id: "26.4", officialSourceVersion: "26.4-snapshot-5", releaseOnly: false, targets: ["client", "server"] }
    ] }));
    const metadata = new Map(["26.3", "26.4-snapshot-5"].map(id => [id,
      JSON.stringify({ id, type: id.includes("snapshot") ? "snapshot" : "release" })]));
    const descriptor = [...metadata].map(([id, bytes]) => ({ id,
      type: id.includes("snapshot") ? "snapshot" : "release",
      sha1: createHash("sha1").update(bytes).digest("hex"),
      url: "https://piston-meta.mojang.com/" + id + ".json" }));
    const fetcher = async url => new Response(url.pathname.endsWith("version_manifest_v2.json")
      ? JSON.stringify({ versions: descriptor }) : metadata.get(path.basename(url.pathname, ".json")));
    const stable = await prepareEnvironment(repository, undefined, base, fetcher);
    const preview = await prepareEnvironment(repository, "26.4", base, fetcher);
    assert.notEqual(stable.root, preview.root);
    assert.equal(stable.version, "26.3");
    assert.equal(preview.officialSourceVersion, "26.4-snapshot-5");
    assert.equal(stable.installationArguments.includes("--experimental"), false);
    assert.equal(preview.installationArguments.includes("--experimental"), true);
    assert.equal(preview.installationArguments.includes("--accept-minecraft-eula"), false);
    assert.equal(preview.installationArguments.includes(preview.minecraftDirectory), true);
    assert.equal(preview.installationArguments.includes(preview.serverDirectory), true);
    assert.deepEqual(JSON.parse(await readFile(path.join(preview.root, "workspace.json"))), preview);
    assert.deepEqual(await readdir(preview.minecraftDirectory), ["versions"]);
    assert.equal(JSON.parse(await readFile(path.join(preview.minecraftDirectory, "versions",
      preview.officialSourceVersion, preview.officialSourceVersion + ".json"))).id, preview.officialSourceVersion);
    const corrupt = async url => new Response(url.pathname.endsWith("version_manifest_v2.json")
      ? JSON.stringify({ versions: descriptor }) : "tampered metadata");
    await assert.rejects(prepareEnvironment(repository, "26.4", base, corrupt), /SHA-1 mismatch/u);
    assert.deepEqual(await readdir(preview.serverDirectory), []);
    assert.deepEqual(await readdir(repository), ["manifests"]);
    await assert.rejects(prepareEnvironment(repository, "unknown", base));
    await assert.rejects(prepareEnvironment(repository, "26.4", repository));
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});
