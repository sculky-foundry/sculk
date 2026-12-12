import { Status, componentResult } from "../result.mjs";
import { classifyUpdate, compareVersions, parseVersion } from "../version.mjs";
import { impactFor } from "./impact.mjs";

export function analyzeJdk(repository, upstream, policy, observedAt) {
  const current = repository.java.exactVersion;
  const allowed = upstream.allowed.version;
  const latest = upstream.upstream.version;
  const currentParsed = parseVersion(current);
  let status = Status.CURRENT;
  let applyPermitted = false;
  let blockerReason = null;
  let reviewReason = null;
  if (!currentParsed || currentParsed.major !== policy.featureLine || repository.java.feature !== policy.featureLine) {
    status = Status.POLICY_VIOLATION;
    blockerReason = `Repository JDK ${current} does not satisfy Eclipse Temurin feature-line policy ${policy.featureLine}`;
  } else if (compareVersions(allowed, current) > 0) {
    status = policy.exactChangeReviewRequired ? Status.APPLY_BLOCKED : Status.UPDATE_AVAILABLE;
    applyPermitted = !policy.exactChangeReviewRequired;
    blockerReason = policy.exactChangeReviewRequired
      ? `Exact runtime change ${current} -> ${allowed} requires owner review of the build toolchain; approval was not fabricated`
      : null;
  } else if (compareVersions(allowed, current) < 0) {
    status = Status.POLICY_VIOLATION;
    blockerReason = `Repository JDK ${current} is newer than the latest allowed GA ${allowed}`;
  }
  if (parseVersion(latest)?.major !== policy.featureLine) {
    reviewReason = `Newer upstream JDK feature line ${parseVersion(latest)?.major} exists; feature-line changes require review`;
  }
  const affected = [
    "build.gradle.kts",
    "gradle.properties",
    ...repository.java.pins.map(pin => pin.path)
  ];
  return componentResult({
    component: "Eclipse Temurin JDK",
    category: "toolchain",
    current,
    latestAllowed: allowed,
    latestUpstream: latest,
    lifecycle: "GA",
    status,
    source: upstream.source,
    observedAt,
    checksum: upstream.allowed.package.checksum,
    archive: upstream.allowed.package.archive,
    releaseTimestamp: upstream.allowed.package.releaseTimestamp,
    ...impactFor("jdk", affected, status !== Status.CURRENT),
    applyPermitted,
    blockerReason,
    reviewReason
  });
}

export async function analyzeGradle(repository, upstream, policy, observedAt, mutationPlan, network) {
  const current = repository.gradle.version;
  const allowed = upstream.allowed.version;
  const latest = upstream.upstream.version;
  const currentParsed = parseVersion(current);
  const expectedWrapper = /expectedGradleWrapperSHA256 = "([0-9a-f]{64})"/.exec(repository.rootBuild)?.[1];
  if (!expectedWrapper) throw new Error("Cannot discover expectedGradleWrapperSHA256");
  let status = Status.CURRENT;
  let applyPermitted = false;
  let blockerReason = null;
  if (repository.gradle.wrapperJarSha256 !== expectedWrapper) {
    status = Status.POLICY_VIOLATION;
    blockerReason = `Tracked Gradle wrapper JAR SHA-256 does not match the authoritative repository pin`;
  } else if (!currentParsed || currentParsed.major !== policy.allowedMajor) {
    status = Status.POLICY_VIOLATION;
    blockerReason = `Gradle ${current} does not satisfy allowed major ${policy.allowedMajor}`;
  } else if (compareVersions(allowed, current) > 0) {
    status = Status.UPDATE_AVAILABLE;
    applyPermitted = policy.sameMajor === "apply-allowed";
  } else if (compareVersions(allowed, current) < 0) {
    status = Status.POLICY_VIOLATION;
    blockerReason = `Gradle ${current} is newer than the latest allowed stable ${allowed}`;
  } else if (repository.gradle.distributionUrl !== upstream.allowed.downloadUrl) {
    status = Status.POLICY_VIOLATION;
    blockerReason = `Pinned Gradle ${current} distribution URL disagrees with official metadata`;
  } else if (repository.gradle.distributionSha256 !== upstream.allowed.distributionChecksum) {
    status = Status.POLICY_VIOLATION;
    blockerReason = `Pinned Gradle ${current} distribution SHA-256 disagrees with official metadata`;
  } else if (repository.gradle.wrapperJarSha256 !== upstream.allowed.wrapperChecksum) {
    status = Status.POLICY_VIOLATION;
    blockerReason = `Pinned Gradle ${current} wrapper JAR SHA-256 disagrees with official metadata`;
  }
  const reviewReason = parseVersion(latest).major !== policy.allowedMajor
    ? `Gradle ${latest} is upstream stable but crosses the allowed major and requires review`
    : null;
  if (status === Status.UPDATE_AVAILABLE && applyPermitted) {
    const oldEscapedUrl = repository.gradle.distributionUrl.replace(":", "\\:");
    const newEscapedUrl = upstream.allowed.downloadUrl.replace(":", "\\:");
    mutationPlan.replace("gradle/wrapper/gradle-wrapper.properties", `distributionSha256Sum=${repository.gradle.distributionSha256}`, `distributionSha256Sum=${upstream.allowed.distributionChecksum}`, `Update Gradle distribution SHA-256 for ${allowed}`);
    mutationPlan.replace("gradle/wrapper/gradle-wrapper.properties", `distributionUrl=${oldEscapedUrl}`, `distributionUrl=${newEscapedUrl}`, `Update Gradle wrapper distribution to ${allowed}`);
    mutationPlan.replace("build.gradle.kts", `val expectedGradleDistributionURL = "${repository.gradle.distributionUrl}"`, `val expectedGradleDistributionURL = "${upstream.allowed.downloadUrl}"`, `Update authoritative Gradle URL to ${allowed}`);
    mutationPlan.replace("build.gradle.kts", `val expectedGradleDistributionSHA256 = "${repository.gradle.distributionSha256}"`, `val expectedGradleDistributionSHA256 = "${upstream.allowed.distributionChecksum}"`, `Update authoritative Gradle distribution SHA-256 to ${allowed}`);
    mutationPlan.replace("build.gradle.kts", `Verifies the committed Gradle ${current} wrapper`, `Verifies the committed Gradle ${allowed} wrapper`, `Update Gradle integrity task description`);
    mutationPlan.replace("build.gradle.kts", `approved ${current} binary distribution`, `approved ${allowed} binary distribution`, `Update Gradle integrity failure diagnostic`);
    if (expectedWrapper !== upstream.allowed.wrapperChecksum) {
      const wrapperUrl = upstream.allowed.downloadUrl.replace(/-bin\.zip$/, "-wrapper.jar");
      const wrapper = await network.bytes(wrapperUrl, { maximumResponseBytes: 4 * 1024 * 1024 });
      network.verifyDigest(wrapper.bytes, "sha256", upstream.allowed.wrapperChecksum);
      mutationPlan.writeBytes(repository.gradle.wrapperJarPath, wrapper.bytes, upstream.allowed.wrapperChecksum, `Update verified Gradle ${allowed} wrapper JAR`);
      mutationPlan.replace("build.gradle.kts", `val expectedGradleWrapperSHA256 = "${expectedWrapper}"`, `val expectedGradleWrapperSHA256 = "${upstream.allowed.wrapperChecksum}"`, `Update Gradle wrapper JAR SHA-256 for ${allowed}`);
    }
  }
  return componentResult({
    component: "Gradle wrapper",
    category: "toolchain",
    current,
    latestAllowed: allowed,
    latestUpstream: latest,
    lifecycle: "STABLE",
    status,
    source: upstream.source,
    observedAt,
    checksum: { algorithm: "SHA-256", value: upstream.allowed.distributionChecksum },
    wrapperChecksum: { algorithm: "SHA-256", value: upstream.allowed.wrapperChecksum },
    releaseTimestamp: upstream.allowed.buildTime,
    ...impactFor("gradle", ["build.gradle.kts", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties"], status !== Status.CURRENT),
    applyPermitted,
    blockerReason,
    reviewReason,
    updateClass: classifyUpdate(current, allowed)
  });
}

export function analyzeNode(repository, upstream, policy, observedAt, mutationPlan) {
  const results = [];
  const production = repository.node.productionLine;
  const productionRelease = upstream.byMajor.get(production);
  const productionLifecycle = upstream.lifecycleFor(production);
  if (!productionRelease) throw new Error(`Official Node index has no repository production line ${production}`);
  const productionCurrent = `${production} (floating LTS line)`;
  const productionAllowed = upstream.latestAllowedLine.release.version;
  const productionStatus = production === upstream.latestAllowedLine.major ? Status.CURRENT : Status.MAJOR_POLICY_REVIEW;
  results.push(componentResult({
    component: "Node.js production LTS",
    category: "toolchain",
    current: productionCurrent,
    latestAllowed: productionAllowed,
    latestUpstream: upstream.upstream.version,
    lifecycle: productionLifecycle.state,
    status: productionStatus,
    source: upstream.source,
    observedAt,
    checksum: null,
    ...impactFor("node", repository.node.pins.filter(pin => pin.value === String(production)).map(pin => pin.path), false),
    applyPermitted: false,
    reviewReason: productionStatus === Status.CURRENT
      ? `Node ${upstream.upstream.major} is upstream Current and policy does not let Current supersede the supported LTS line`
      : `Production Node line ${production} differs from policy LTS line ${upstream.latestAllowedLine.major}`
  }));

  const floor = repository.node.engineFloor;
  const floorLifecycle = upstream.lifecycleFor(floor);
  let floorStatus = Status.CURRENT;
  let floorApply = false;
  let blockerReason = null;
  const targetFloor = upstream.oldestAllowedLine.major;
  if (floorLifecycle.state === "EOL") {
    floorStatus = Status.EOL;
    floorApply = policy.eolRemediation === "apply-allowed";
  } else if (floorLifecycle.approaching) {
    floorStatus = Status.EOL_APPROACHING;
  } else if (!policy.supportedLtsLines.includes(floor)) {
    floorStatus = Status.POLICY_VIOLATION;
    blockerReason = `Node ${floor} is outside supported LTS policy ${policy.supportedLtsLines.join(", ")}`;
  }
  const floorAffected = repository.node.pins.filter(pin => Number(pin.value) === floor).map(pin => pin.path);
  if (floorApply && targetFloor !== floor) {
    for (const workflow of repository.workflows) {
      const literalPins = workflow.nodeVersions.filter(pin => !pin.matrix && Number(pin.value) === floor);
      if (literalPins.length > 0) {
        const pinNeedle = `node-version: "${floor}"`;
        const pinCount = workflow.text.split(pinNeedle).length - 1;
        if (pinCount > 0) mutationPlan.replace(workflow.path, pinNeedle, `node-version: "${targetFloor}"`, `Replace EOL Node ${floor} workflow pin`, pinCount);
        const labelNeedle = `Node.js ${floor}`;
        const labelCount = workflow.text.split(labelNeedle).length - 1;
        if (labelCount > 0) mutationPlan.replace(workflow.path, labelNeedle, `Node.js ${targetFloor}`, `Update Node workflow labels`, labelCount);
      }
    }
  }
  results.push(componentResult({
    component: "Node.js minimum supported line",
    category: "toolchain",
    current: String(floor),
    latestAllowed: `${targetFloor} (${upstream.oldestAllowedLine.release.version})`,
    latestUpstream: upstream.upstream.version,
    lifecycle: floorLifecycle.state,
    lifecycleEnd: floorLifecycle.end,
    status: floorStatus,
    source: upstream.lifecycleSource,
    observedAt,
    checksum: null,
    ...impactFor("node", floorAffected, floorStatus !== Status.CURRENT),
    applyPermitted: floorApply,
    blockerReason
  }));

  return results;
}
