import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { dirname, resolve } from "node:path";

import { analyzeGradleReleases } from "../sources/gradle.mjs";
import { analyzeNodeReleases } from "../sources/node.mjs";
import { parseMavenMetadata } from "../sources/maven-central.mjs";
import { adoptiumInternals } from "../sources/adoptium.mjs";
import { githubInternals } from "../sources/github.mjs";
import { repositoryInternals } from "../repository-state.mjs";
import { classifyUpdate, compareVersions, isPrerelease, newestVersion } from "../version.mjs";
import { Status, componentResult, sortResults, summarize } from "../result.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));
const fixture = name => readFile(resolve(HERE, "fixtures", name), "utf8");

test("version ordering distinguishes patch, minor, and major updates", () => {
  assert.equal(compareVersions("1.0.1", "1.0.0"), 1);
  assert.equal(classifyUpdate("1.0.0", "1.0.1"), "patch");
  assert.equal(classifyUpdate("1.0.0", "1.1.0"), "minor");
  assert.equal(classifyUpdate("1.0.0", "2.0.0"), "major");
  assert.equal(classifyUpdate("1.0.0", "1.0.0"), "current");
});

test("stable versions outrank prereleases and prereleases are detectable", () => {
  assert.equal(compareVersions("2.0.0", "2.0.0-rc1") > 0, true);
  assert.equal(isPrerelease("2.0.0-rc1"), true);
  assert.equal(newestVersion(["1.9.0", "2.0.0-rc1", "2.0.0"]), "2.0.0");
});

test("Gradle stable policy ignores RC and selects same-major allowed plus upstream", async () => {
  const releases = JSON.parse(await fixture("gradle-releases.json"));
  const result = analyzeGradleReleases(releases, 9);
  assert.equal(result.allowed.version, "9.7.1");
  assert.equal(result.upstream.version, "10.0");
  assert.equal(result.stable.some(version => version.includes("rc")), false);
});

test("Node lifecycle identifies Current, Active LTS, Maintenance LTS, and EOL", async () => {
  const index = JSON.parse(await fixture("node-index.json"));
  const schedule = JSON.parse(await fixture("node-schedule.json"));
  const policy = { supportedLtsLines: [22, 24], eolApproachingDays: 120 };
  const result = analyzeNodeReleases(index, schedule, policy, "2026-08-23T00:00:00.000Z");
  assert.equal(result.lifecycleFor(26).state, "CURRENT");
  assert.equal(result.lifecycleFor(24).state, "ACTIVE_LTS");
  assert.equal(result.lifecycleFor(22).state, "MAINTENANCE_LTS");
  assert.equal(result.lifecycleFor(20).state, "EOL");
  assert.equal(result.latestAllowedLine.release.version, "24.19.0");
  assert.equal(result.upstream.version, "26.7.0");
});

test("Node lifecycle flags approaching EOL within the policy window", async () => {
  const index = JSON.parse(await fixture("node-index.json"));
  const schedule = JSON.parse(await fixture("node-schedule.json"));
  const result = analyzeNodeReleases(index, schedule, { supportedLtsLines: [22, 24], eolApproachingDays: 120 }, "2027-02-01T00:00:00.000Z");
  assert.equal(result.lifecycleFor(22).approaching, true);
});

test("Node Current is not treated as an allowed LTS line before LTS begins", async () => {
  const index = JSON.parse(await fixture("node-index.json"));
  const schedule = JSON.parse(await fixture("node-schedule.json"));
  const result = analyzeNodeReleases(index, schedule, { supportedLtsLines: [24, 26], eolApproachingDays: 120 }, "2026-08-23T00:00:00.000Z");
  assert.equal(result.latestAllowedLine.major, 24);
  assert.equal(result.lifecycleFor(26).state, "CURRENT");
});

test("Maven metadata filters beta and RC versions while retaining patch, minor, and major", async () => {
  const versions = parseMavenMetadata(await fixture("maven-metadata.xml"), "example.group", "example-artifact");
  assert.deepEqual(versions, ["1.0.0", "1.0.1", "1.1.0", "2.0.0", "2.1.0"]);
  assert.equal(classifyUpdate("1.0.0", versions.filter(version => version.startsWith("1.")).at(-1)), "minor");
  assert.equal(classifyUpdate("1.0.0", versions.at(-1)), "major");
});

test("Maven metadata rejects conflicting identity", async () => {
  const xml = await fixture("maven-metadata.xml");
  assert.throws(() => parseMavenMetadata(xml, "wrong.group", "example-artifact"), /identity mismatch/);
});

test("Gradle dependency discovery reads real Kotlin DSL declarations", () => {
  const dependencies = repositoryInternals.discoverDependencies([
    { path: "a/build.gradle.kts", text: 'implementation("g:a:1.2.3")\ntestImplementation("g:t:4.5.6")\nimplementation(project(":local"))\n' }
  ]);
  assert.deepEqual(dependencies.map(item => `${item.coordinate}:${item.version}`), ["g:a:1.2.3", "g:t:4.5.6"]);
});

test("Adoptium exact version and checksum metadata retain build identity", () => {
  const asset = {
    version_data: { major: 26, minor: 0, security: 2, patch: 0, build: 10 },
    timestamp: "2026-07-21T00:00:00Z",
    release_name: "jdk-26.0.2+10",
    binary: { package: { name: "OpenJDK26U-jdk_x64_windows_hotspot_26.0.2_10.zip", checksum: "a".repeat(64), size: 123, link: "https://github.com/example/archive.zip" } }
  };
  assert.equal(adoptiumInternals.exactVersion(asset), "26.0.2+10");
  assert.equal(adoptiumInternals.packageMetadata(asset).checksum.value, "a".repeat(64));
});

test("GitHub stable release selection ignores prerelease records", async () => {
  const releases = githubInternals.stableReleases(JSON.parse(await fixture("github-releases.json")), "example/action");
  assert.deepEqual(releases.map(release => release.tag), ["v5.9.0", "v6.0.0", "v6.1.0"]);
});

test("result ordering and summary are deterministic", () => {
  const base = {
    current: "1",
    latestAllowed: "1",
    latestUpstream: "1",
    lifecycle: "SUPPORTED",
    source: "https://official.test",
    observedAt: "2026-08-23T00:00:00Z",
    checksum: null,
    affectedFiles: [],
    requiredValidation: [],
    canonicalSourceIdentityImpact: "NONE",
    releaseEvidenceImpact: "NONE",
    applyPermitted: false
  };
  const results = sortResults([
    componentResult({ ...base, component: "z", category: "b", status: Status.UPDATE_AVAILABLE }),
    componentResult({ ...base, component: "a", category: "a", status: Status.CURRENT }),
    componentResult({ ...base, component: "b", category: "a", status: Status.EOL })
  ]);
  assert.deepEqual(results.map(result => result.component), ["a", "b", "z"]);
  assert.deepEqual(summarize(results), {
    current: 1,
    updates: 1,
    securityUpdates: 0,
    eol: 1,
    eolApproaching: 0,
    policyReviews: 0,
    minecraftPreviewAdvances: 0,
    minecraftRebases: 0,
    unavailableUpstreams: 0,
    applyBlocked: 0
  });
});
