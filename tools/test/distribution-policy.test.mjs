import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { discoverRepositoryState } from "../release-radar/repository-state.mjs";

const root = new URL("../../", import.meta.url);
const read = name => readFile(new URL(name, root), "utf8");

test("repository discovery uses current developer pins without retired package metadata", async () => {
  const state = await discoverRepositoryState(root);
  assert.equal(state.node.engineFloor, 22);
  assert.equal(state.java.exactVersion, "26.0.2+10");
  assert.equal(state.tracked.has(".github/workflows/channel-index.yml"), false);
  assert.equal(state.minecraft.trackedPreview, null);
  assert.equal(state.minecraft.recommendedStable.officialSourceVersion, "26.4");
});

test("distribution exposes Java and source archives without deferred bootstrap tooling", async () => {
  assert.equal(existsSync(new URL("npm/", root)), false);
  assert.equal(existsSync(new URL("tools/release/", root)), false);
  const build = await read("build.gradle.kts");
  assert.doesNotMatch(build, /npmPackage|npmTest|NpmRelease|NpmDevelopment/u);
  assert.match(build, /verifyReleaseArtifactChecksums/u);
  assert.match(build, /verifyAssetsPackage/u);
  assert.match(build, /repositoryToolsTest/u);
});

test("release validation has no publication permissions or upload actions", async () => {
  const workflow = await read(".github/workflows/release.yml");
  assert.doesNotMatch(workflow, /contents: write|id-token: write|upload-artifact|publish:|NPM_TOKEN/u);
  assert.match(workflow, /contents: read/u);
  assert.match(workflow, /releaseReadiness/u);
  assert.match(workflow, /verifyNoMinecraftArtifacts/u);
});
