import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { access, mkdtemp, readFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { dirname, resolve } from "node:path";

import { MutationPlan } from "../apply.mjs";
import { analyzeMinecraft } from "../analyzers/minecraft.mjs";
import { aggregateCompatibility, classifyCompatibility, Compatibility } from "../analyzers/minecraft-compatibility.mjs";
import { createNetworkClient } from "../network.mjs";
import { repositoryInternals } from "../repository-state.mjs";
import { analyzeMinecraftManifest, comparePreview, fetchMinecraftVersionMetadata, parsePreviewIdentity, previewTransition, PreviewStage, selectPreviewCandidate } from "../sources/minecraft.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));

test("exact inherited removals match production ordering and reject ambiguous plans", () => {
  const templates = new Map([["base.json", { steps: [{ id: "obsolete" }, { id: "kept" }] }]]);
  assert.deepEqual(repositoryInternals.resolvePatchContract({
    inherits: "base.json", removedSteps: ["obsolete"], steps: [{ id: "replacement" }]
  }, templates).map(step => step.id), ["kept", "replacement"]);
  for (const removedSteps of [["missing"], ["obsolete", "obsolete"]]) {
    assert.throws(() => repositoryInternals.resolvePatchContract({ inherits: "base.json", removedSteps }, templates));
  }
  assert.throws(() => repositoryInternals.resolvePatchContract({
    inherits: "base.json", removedSteps: ["obsolete"], stepOverrides: [{ id: "obsolete" }]
  }, templates));
  assert.throws(() => repositoryInternals.resolvePatchContract({ removedSteps: [] }, templates));
});

function entries(ids) {
  return ids.map((id, upstreamIndex) => ({
    id,
    type: "snapshot",
    upstreamIndex,
    releaseTime: `2026-08-${String(20 - upstreamIndex).padStart(2, "0")}T00:00:00Z`,
    preview: parsePreviewIdentity(id)
  }));
}

function selected(ids, line = "26.x") {
  return selectPreviewCandidate(entries(ids), line).candidate?.id;
}

test("snapshot advancement selects the newest snapshot sequence", () => {
  assert.equal(selected(["26.x-snapshot-8", "26.x-snapshot-9"]), "26.x-snapshot-9");
});

test("pre-release outranks a newer-timestamp snapshot", () => {
  assert.equal(selected(["26.x-snapshot-9", "26.x-pre1"]), "26.x-pre1");
});

test("newest pre-release wins within pre-release stage", () => {
  assert.equal(selected(["26.x-snapshot-15", "26.x-pre2", "26.x-pre3"]), "26.x-pre3");
});

test("release candidate outranks pre-release and snapshot", () => {
  assert.equal(selected(["26.x-snapshot-20", "26.x-pre7", "26.x-rc1"]), "26.x-rc1");
});

test("lower maturity cannot supersede an RC even with newer timestamp", () => {
  assert.equal(selected(["26.x-rc1", "26.x-pre9", "26.x-snapshot-25"]), "26.x-rc1");
});

test("newest release candidate wins within RC stage", () => {
  assert.equal(selected(["26.x-rc1", "26.x-rc2", "26.x-pre10"]), "26.x-rc2");
});

test("tracked pre-release rejects snapshot regression", () => {
  const candidate = parsePreviewIdentity("26.x-snapshot-30");
  const tracked = parsePreviewIdentity("26.x-pre3");
  assert.equal(comparePreview(candidate, tracked) < 0, true);
});

test("tracked RC rejects pre-release and snapshot regression", () => {
  const candidate = selectPreviewCandidate(entries(["26.x-pre11", "26.x-snapshot-40"]), "26.x").candidate.preview;
  assert.equal(comparePreview(candidate, parsePreviewIdentity("26.x-rc2")) < 0, true);
});

test("other development line is reported and does not replace tracked line", async () => {
  const manifest = JSON.parse(await readFile(resolve(HERE, "fixtures", "minecraft-manifest.json"), "utf8"));
  const result = analyzeMinecraftManifest(manifest, "26.3");
  assert.equal(result.candidate.id, "26.3-rc2");
  assert.deepEqual(result.otherLines.map(item => item.releaseLine), ["26.4"]);
  assert.equal(result.otherLines[0].id, "26.4-snapshot-1");
});

test("historical preview lines are not misreported as new development lines", () => {
  const manifest = {
    latest: { release: "26.2", snapshot: "26.3-snapshot-9" },
    versions: [
      { id: "26.3-snapshot-9", type: "snapshot", url: "https://piston-meta.mojang.com/new.json", sha1: "1".repeat(40) },
      { id: "26.2-rc1", type: "snapshot", url: "https://piston-meta.mojang.com/old.json", sha1: "2".repeat(40) },
      { id: "1.21.9-rc1", type: "snapshot", url: "https://piston-meta.mojang.com/ancient.json", sha1: "3".repeat(40) },
      { id: "26.2", type: "release", url: "https://piston-meta.mojang.com/stable.json", sha1: "4".repeat(40) }
    ]
  };
  assert.deepEqual(analyzeMinecraftManifest(manifest, "26.3").otherLines, []);
});

test("pre-release to RC transition is explicit", () => {
  assert.equal(previewTransition(parsePreviewIdentity("26.x-pre4"), parsePreviewIdentity("26.x-rc1")), "PRE_RELEASE_TO_RELEASE_CANDIDATE");
});

test("snapshot to pre-release transition is explicit", () => {
  assert.equal(previewTransition(parsePreviewIdentity("26.x-snapshot-9"), parsePreviewIdentity("26.x-pre1")), "SNAPSHOT_TO_PRE_RELEASE");
});

test("RC to stable is not represented as ordinary preview advancement", () => {
  assert.equal(parsePreviewIdentity("26.x"), null);
  assert.equal(previewTransition(parsePreviewIdentity("26.x-rc2"), parsePreviewIdentity("26.x")), null);
});

function observation(overrides = {}) {
  return {
    artifact: { sha1: "a".repeat(40), size: 100 },
    javaMajor: 26,
    surfaceKnown: true,
    classes: {
      "A.class": { sha256: "1", patchContextHash: "p1", members: [{ name: "run", descriptor: "()V", access: "public" }] }
    },
    resources: { "assets/example.json": "r1" },
    ...overrides
  };
}

test("compatibility classifies exact artefact identity", () => {
  assert.equal(classifyCompatibility(observation(), observation()), Compatibility.EXACT_COMPATIBLE);
});

test("compatibility classifies metadata-only artefact delta", () => {
  assert.equal(classifyCompatibility(observation(), observation({ artifact: { sha1: "b".repeat(40), size: 101 } })), Compatibility.METADATA_ONLY_DELTA);
});

test("compatibility classifies bounded patch-context delta", () => {
  const candidate = observation({
    artifact: { sha1: "b".repeat(40), size: 101 },
    classes: { "A.class": { sha256: "2", patchContextHash: "p2", members: [{ name: "run", descriptor: "()V", access: "public" }] } }
  });
  assert.equal(classifyCompatibility(observation(), candidate), Compatibility.PATCH_CONTEXT_DELTA);
});

test("compatibility classifies descriptor and access changes as ABI delta", () => {
  const candidate = observation({
    artifact: { sha1: "b".repeat(40), size: 101 },
    classes: { "A.class": { sha256: "2", patchContextHash: "p2", members: [{ name: "run", descriptor: "(I)V", access: "private" }] } }
  });
  assert.equal(classifyCompatibility(observation(), candidate), Compatibility.ABI_DELTA);
});

test("compatibility classifies resource delta", () => {
  const candidate = observation({ artifact: { sha1: "b".repeat(40), size: 101 }, resources: { "assets/example.json": "r2" } });
  assert.equal(classifyCompatibility(observation(), candidate), Compatibility.RESOURCE_DELTA);
});

test("compatibility classifies Java runtime delta", () => {
  assert.equal(classifyCompatibility(observation(), observation({ artifact: { sha1: "b".repeat(40), size: 101 }, javaMajor: 27 })), Compatibility.JAVA_RUNTIME_DELTA);
});

test("unknown candidate surface requires semantic review", () => {
  assert.equal(classifyCompatibility(observation(), observation({ artifact: { sha1: "b".repeat(40), size: 101 }, surfaceKnown: false })), Compatibility.SEMANTIC_REVIEW_REQUIRED);
});

test("mixed component compatibility aggregates to the most restrictive result", () => {
  assert.equal(aggregateCompatibility([Compatibility.EXACT_COMPATIBLE, Compatibility.PATCH_CONTEXT_DELTA, Compatibility.ABI_DELTA]), Compatibility.ABI_DELTA);
});

test("final stable artefact differing from RC is not exact promotion", () => {
  const rc = observation();
  const stable = observation({
    artifact: { sha1: "c".repeat(40), size: 102 },
    classes: { "A.class": { sha256: "3", patchContextHash: "stable", members: [{ name: "run", descriptor: "()V", access: "public" }] } }
  });
  assert.equal(classifyCompatibility(rc, stable), Compatibility.PATCH_CONTEXT_DELTA);
});

test("Minecraft version metadata must match the manifest SHA-1 and type", async () => {
  const metadata = {
    id: "26.3-snapshot-9",
    type: "snapshot",
    javaVersion: { majorVersion: 26 },
    downloads: {
      client: { sha1: "a".repeat(40), size: 100, url: "https://piston-data.mojang.com/client.jar" },
      server: { sha1: "b".repeat(40), size: 200, url: "https://piston-data.mojang.com/server.jar" }
    }
  };
  const bytes = Buffer.from(JSON.stringify(metadata));
  const client = createNetworkClient({
    allowedOrigins: ["https://piston-meta.mojang.com"],
    timeoutMilliseconds: 100,
    maximumResponseBytes: 4096,
    maximumRedirects: 1
  }, { fetchImpl: async () => new Response(bytes, { status: 200 }) });
  const entry = {
    id: metadata.id,
    type: metadata.type,
    url: "https://piston-meta.mojang.com/version.json",
    sha1: createHash("sha1").update(bytes).digest("hex")
  };
  assert.equal((await fetchMinecraftVersionMetadata(client, entry)).id, metadata.id);
  await assert.rejects(
    () => fetchMinecraftVersionMetadata(client, { ...entry, sha1: "0".repeat(40) }),
    error => error.kind === "INTEGRITY_FAILURE"
  );
  const conflictingBytes = Buffer.from(JSON.stringify({ ...metadata, type: "release" }));
  const conflictingClient = createNetworkClient({
    allowedOrigins: ["https://piston-meta.mojang.com"],
    timeoutMilliseconds: 100,
    maximumResponseBytes: 4096,
    maximumRedirects: 1
  }, { fetchImpl: async () => new Response(conflictingBytes, { status: 200 }) });
  await assert.rejects(
    () => fetchMinecraftVersionMetadata(conflictingClient, {
      ...entry,
      sha1: createHash("sha1").update(conflictingBytes).digest("hex")
    }),
    error => error.kind === "SCHEMA_FAILURE"
  );
});

function liveMetadata(id, type = "release") {
  return {
    id,
    type,
    javaMajor: 26,
    downloads: {
      client: { sha1: "a".repeat(40), size: 100, url: "https://piston-data.mojang.com/client.jar" },
      server: { sha1: "b".repeat(40), size: 200, url: "https://piston-data.mojang.com/server.jar" }
    }
  };
}

function liveAdapter(minecraftVersion, component, target, side) {
  const artifact = side === "client"
    ? { sha1: "a".repeat(40), size: 100 }
    : { sha1: "b".repeat(40), size: 200 };
  return {
    minecraftVersion,
    component,
    target,
    side,
    patchSet: { expectedOfficialJarSha1: artifact.sha1, expectedOfficialJarSize: artifact.size },
    touchSurface: { classes: [], resources: [] },
    adapterPath: `patches/${target}/${minecraftVersion}/adapter.json`,
    patchSetPath: `patches/${target}/${minecraftVersion}/patch-set.json`,
    runtimePath: `patches/${target}/${minecraftVersion}/runtime.properties`
  };
}

function liveRepository() {
  const adapters = [];
  for (const version of ["26.2", "26.3"]) {
    adapters.push(
      liveAdapter(version, "client-frontend", "client", "client"),
      liveAdapter(version, "integrated-logical-server", "client", "client"),
      liveAdapter(version, "dedicated-logical-server", "server", "server")
    );
  }
  return {
    minecraft: {
      trackedPreview: { id: "26.3", officialSourceVersion: "26.3-snapshot-9" },
      stableVersions: [{ id: "26.2", releaseOnly: true }],
      recommendedStable: { id: "26.2" },
      adapters,
      supportedVersionsText: "26.3-snapshot-9",
      validationStatusText: "26.3-snapshot-9"
    }
  };
}

function liveUpstream() {
  const candidate = {
    id: "26.3-snapshot-9",
    preview: parsePreviewIdentity("26.3-snapshot-9")
  };
  return {
    source: "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json",
    candidate,
    latestStable: { id: "26.2" },
    otherLines: [],
    stages: {
      [PreviewStage.SNAPSHOT]: [candidate],
      [PreviewStage.PRE_RELEASE]: [],
      [PreviewStage.RELEASE_CANDIDATE]: []
    }
  };
}

function analyzeLive(repository) {
  return analyzeMinecraft(
    repository,
    liveUpstream(),
    new Map([
      ["26.2", liveMetadata("26.2")],
      ["26.3-snapshot-9", liveMetadata("26.3-snapshot-9", "snapshot")]
    ]),
    { preview: { applyCompatibleClassifications: [Compatibility.EXACT_COMPATIBLE, Compatibility.METADATA_ONLY_DELTA] } },
    "2026-08-23T00:00:00Z",
    new MutationPlan("C:\\fixture", ["manifests/*.json", "patches/**"])
  );
}

test("current preview and every stable component are checked against Mojang artefact identity", () => {
  const exact = analyzeLive(liveRepository());
  assert.equal(exact.results.find(result => result.category === "minecraft-preview").status, "CURRENT");
  assert.equal(exact.results.find(result => result.category === "minecraft-stable").status, "CURRENT");
  assert.equal(exact.report.stableVersions[0].aggregate, Compatibility.EXACT_COMPATIBLE);

  const badPreview = liveRepository();
  badPreview.minecraft.adapters.find(adapter => adapter.minecraftVersion === "26.3").patchSet.expectedOfficialJarSha1 = "c".repeat(40);
  assert.equal(
    analyzeLive(badPreview).results.find(result => result.category === "minecraft-preview").status,
    "ADAPTER_REBASE_REQUIRED"
  );

  const badStable = liveRepository();
  badStable.minecraft.adapters.find(adapter => adapter.minecraftVersion === "26.2" && adapter.side === "server").patchSet.expectedOfficialJarSize = 201;
  assert.equal(
    analyzeLive(badStable).results.find(result => result.category === "minecraft-stable").status,
    "ADAPTER_REBASE_REQUIRED"
  );
});

test("the stable channel is checked when the catalogue has no preview", () => {
  const repository = liveRepository();
  repository.minecraft.trackedPreview = null;
  const analyzed = analyzeLive(repository);
  assert.deepEqual(analyzed.results.map(({ category, status }) => [category, status]),
    [["minecraft-stable", "CURRENT"]]);
  assert.equal(analyzed.report.trackedExactPreview, null);
  assert.equal(analyzed.report.stableVersions[0].aggregate, Compatibility.EXACT_COMPATIBLE);
});

test("fixture compatibility analysis leaves no Minecraft artefact workspace", async () => {
  const root = await mkdtemp(join(tmpdir(), "sculk-radar-minecraft-"));
  classifyCompatibility(observation(), observation({ artifact: { sha1: "b".repeat(40), size: 101 } }));
  await assert.rejects(() => access(join(root, "_")));
});
