import assert from "node:assert/strict";
import test from "node:test";

import { MutationPlan } from "../apply.mjs";
import { analyzeDependency } from "../analyzers/dependencies.mjs";
import { analyzeGradle, analyzeJdk, analyzeNode } from "../analyzers/toolchain.mjs";
import { analyzeNodeReleases } from "../sources/node.mjs";

const observedAt = "2026-08-23T00:00:00.000Z";

function jdkRepository(version = "26.0.2+10") {
  return {
    java: {
      exactVersion: version,
      feature: 26,
      pins: [{ path: ".github/workflows/ci.yml" }],

    }
  };
}

function jdkSource(allowed = "26.0.2+10", upstream = "27.0.0+1") {
  return {
    source: "https://api.adoptium.net",
    allowed: { version: allowed, package: { checksum: { algorithm: "SHA-256", value: "b".repeat(64) }, archive: "jdk.zip", releaseTimestamp: "2026-07-01T00:00:00Z" } },
    upstream: { version: upstream }
  };
}

test("Temurin same-feature current pin remains current while newer feature line is reviewed", () => {
  const result = analyzeJdk(jdkRepository(), jdkSource(), { featureLine: 26, exactChangeReviewRequired: true }, observedAt);
  assert.equal(result.status, "CURRENT");
  assert.match(result.reviewReason, /feature line 27/);
  assert.equal(result.checksum.value, "b".repeat(64));
});

test("Temurin same-feature update is apply-blocked by exact build-toolchain owner review", () => {
  const result = analyzeJdk(jdkRepository(), jdkSource("26.0.3+1"), { featureLine: 26, exactChangeReviewRequired: true }, observedAt);
  assert.equal(result.status, "APPLY_BLOCKED");
  assert.equal(result.applyPermitted, false);
  assert.match(result.blockerReason, /owner review/);
});

test("Gradle same-major stable update is planned with official checksums and major review", async () => {
  const repository = {
    gradle: {
      version: "9.7.0",
      distributionUrl: "https://services.gradle.org/distributions/gradle-9.7.0-bin.zip",
      distributionSha256: "a".repeat(64),
      wrapperJarPath: "gradle/wrapper/gradle-wrapper.jar",
      wrapperJarSha256: "b".repeat(64)
    },
    rootBuild: `val expectedGradleWrapperSHA256 = "${"b".repeat(64)}"`
  };
  const upstream = {
    source: "https://services.gradle.org/versions/all",
    allowed: {
      version: "9.7.1",
      downloadUrl: "https://services.gradle.org/distributions/gradle-9.7.1-bin.zip",
      distributionChecksum: "c".repeat(64),
      wrapperChecksum: "b".repeat(64),
      buildTime: "20260819000000+0000"
    },
    upstream: { version: "10.0" }
  };
  const plan = new MutationPlan("C:\\fixture", ["build.gradle.kts", "gradle/wrapper/*"]);
  const result = await analyzeGradle(repository, upstream, { allowedMajor: 9, sameMajor: "apply-allowed" }, observedAt, plan, {});
  assert.equal(result.status, "UPDATE_AVAILABLE");
  assert.equal(result.applyPermitted, true);
  assert.equal(result.checksum.value, "c".repeat(64));
  assert.match(result.reviewReason, /crosses the allowed major/);
  assert.equal(plan.changedFiles.includes("gradle/wrapper/gradle-wrapper.properties"), true);
});

test("Gradle wrapper mismatch blocks a false CURRENT or update result", async () => {
  const repository = {
    gradle: {
      version: "9.7.1",
      distributionUrl: "https://services.gradle.org/distributions/gradle-9.7.1-bin.zip",
      distributionSha256: "a".repeat(64),
      wrapperJarPath: "gradle/wrapper/gradle-wrapper.jar",
      wrapperJarSha256: "c".repeat(64)
    },
    rootBuild: `val expectedGradleWrapperSHA256 = "${"b".repeat(64)}"`
  };
  const upstream = {
    source: "https://services.gradle.org/versions/all",
    allowed: {
      version: "9.7.1",
      downloadUrl: "https://services.gradle.org/distributions/gradle-9.7.1-bin.zip",
      distributionChecksum: "a".repeat(64),
      wrapperChecksum: "b".repeat(64),
      buildTime: "20260819000000+0000"
    },
    upstream: { version: "9.7.1" }
  };
  const plan = new MutationPlan("C:\\fixture", ["build.gradle.kts", "gradle/wrapper/*"]);
  const result = await analyzeGradle(repository, upstream, { allowedMajor: 9, sameMajor: "apply-allowed" }, observedAt, plan, {});
  assert.equal(result.status, "POLICY_VIOLATION");
  assert.equal(result.applyPermitted, false);
  assert.match(result.blockerReason, /wrapper JAR SHA-256/);
  assert.deepEqual(plan.changedFiles, []);
});

test("Gradle CURRENT requires the official wrapper checksum and distribution URL", async () => {
  const localWrapper = "b".repeat(64);
  const repository = {
    gradle: {
      version: "9.7.1",
      distributionUrl: "https://services.gradle.org/distributions/gradle-9.7.1-bin.zip",
      distributionSha256: "a".repeat(64),
      wrapperJarPath: "gradle/wrapper/gradle-wrapper.jar",
      wrapperJarSha256: localWrapper
    },
    rootBuild: `val expectedGradleWrapperSHA256 = "${localWrapper}"`
  };
  const upstream = {
    source: "https://services.gradle.org/versions/all",
    allowed: {
      version: "9.7.1",
      downloadUrl: repository.gradle.distributionUrl,
      distributionChecksum: repository.gradle.distributionSha256,
      wrapperChecksum: "c".repeat(64),
      buildTime: "20260819000000+0000"
    },
    upstream: { version: "9.7.1" }
  };
  const result = await analyzeGradle(
    repository,
    upstream,
    { allowedMajor: 9, sameMajor: "apply-allowed" },
    observedAt,
    new MutationPlan("C:\\fixture", ["build.gradle.kts", "gradle/wrapper/*"]),
    {}
  );
  assert.equal(result.status, "POLICY_VIOLATION");
  assert.match(result.blockerReason, /official metadata/);
});

test("repository referencing EOL Node line receives bounded remediation plan", () => {
  const index = [
    { version: "v26.7.0", date: "2026-08-05", lts: false, security: false },
    { version: "v24.19.0", date: "2026-08-03", lts: "Krypton", security: false },
    { version: "v22.22.0", date: "2026-07-15", lts: "Jod", security: false },
    { version: "v20.20.0", date: "2026-03-24", lts: "Iron", security: true }
  ];
  const schedule = {
    v20: { start: "2023-04-18", lts: "2023-10-24", maintenance: "2024-10-22", end: "2026-04-30" },
    v22: { start: "2024-04-24", lts: "2024-10-29", maintenance: "2025-10-21", end: "2027-04-30" },
    v24: { start: "2025-05-06", lts: "2025-10-28", maintenance: "2026-10-20", end: "2028-04-30" },
    v26: { start: "2026-05-05", lts: "2026-10-27", maintenance: "2027-10-19", end: "2029-04-30" }
  };
  const policy = { supportedLtsLines: [22, 24], eolApproachingDays: 120, eolRemediation: "apply-allowed" };
  const upstream = { source: "node", lifecycleSource: "schedule", ...analyzeNodeReleases(index, schedule, policy, observedAt) };
  const workflowText = 'name: Set up Node.js 20\n  node-version: "20"\n';
  const repository = {
    node: {
      productionLine: 24,
      engineFloor: 20,
      pins: [{ path: ".github/workflows/ci.yml", line: 2, value: "20" }, { path: ".github/workflows/release.yml", line: 2, value: "24" }]
    },
    workflows: [{ path: ".github/workflows/ci.yml", text: workflowText, nodeVersions: [{ path: ".github/workflows/ci.yml", line: 2, value: "20" }] }]
  };
  const plan = new MutationPlan("C:\\fixture", [".github/workflows/*.yml"]);
  const results = analyzeNode(repository, upstream, policy, observedAt, plan);
  const floor = results.find(result => result.component === "Node.js minimum supported line");
  assert.equal(floor.status, "EOL");
  assert.equal(floor.applyPermitted, true);
  assert.deepEqual(plan.changedFiles, [".github/workflows/ci.yml"]);
});

test("Maven patch update is applyable while newer major remains a review", () => {
  const dependency = { coordinate: "g:a", group: "g", artifact: "a", version: "1.0.0", path: "build.gradle.kts" };
  const plan = new MutationPlan("C:\\fixture", ["build.gradle.kts"]);
  const result = analyzeDependency(
    [dependency],
    { source: "maven", observedDigest: "a".repeat(64), versions: ["1.0.0", "1.0.1", "2.0.0"], allowed: "1.0.1", upstream: "2.0.0" },
    { patch: "apply-allowed", minor: "apply-allowed", major: "review-required" },
    observedAt,
    plan
  );
  assert.equal(result.status, "UPDATE_AVAILABLE");
  assert.equal(result.updateClass, "patch");
  assert.equal(result.applyPermitted, true);
  assert.match(result.reviewReason, /crosses the pinned major/);
});
