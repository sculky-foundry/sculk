import { Status, componentResult } from "../result.mjs";
import { classifyUpdate, compareVersions, parseVersion } from "../version.mjs";
import { impactFor } from "./impact.mjs";

export function analyzeDependency(repositoryDependencies, sourceState, policy, observedAt, mutationPlan) {
  const currentVersions = [...new Set(repositoryDependencies.map(dependency => dependency.version))];
  if (currentVersions.length !== 1) {
    throw new Error(`${repositoryDependencies[0].coordinate} has conflicting repository versions: ${currentVersions.join(", ")}`);
  }
  const current = currentVersions[0];
  const allowed = sourceState.allowed;
  const latest = sourceState.upstream;
  let status = Status.CURRENT;
  let applyPermitted = false;
  let blockerReason = null;
  const currentParsed = parseVersion(current);
  if (!sourceState.versions.includes(current)) {
    status = Status.UNVERIFIED;
    blockerReason = `Pinned Maven version ${current} is absent from official metadata`;
  } else if (compareVersions(allowed, current) > 0) {
    status = Status.UPDATE_AVAILABLE;
    const updateClass = classifyUpdate(current, allowed);
    applyPermitted = policy[updateClass] === "apply-allowed";
  } else if (compareVersions(allowed, current) < 0) {
    status = Status.POLICY_VIOLATION;
    blockerReason = `Pinned Maven version ${current} is newer than latest allowed ${allowed}`;
  }
  const reviewReason = currentParsed && parseVersion(latest).major !== currentParsed.major
    ? `Maven ${latest} crosses the pinned major and requires policy review`
    : null;
  if (status === Status.UPDATE_AVAILABLE && applyPermitted) {
    const byFile = new Map();
    for (const dependency of repositoryDependencies) {
      byFile.set(dependency.path, (byFile.get(dependency.path) ?? 0) + 1);
    }
    for (const [path, count] of byFile) {
      mutationPlan.replace(path, `${repositoryDependencies[0].coordinate}:${current}`, `${repositoryDependencies[0].coordinate}:${allowed}`, `Update ${repositoryDependencies[0].coordinate} to ${allowed}`, count);
    }
  }
  const affected = [...new Set(repositoryDependencies.map(dependency => dependency.path))];
  if (status !== Status.CURRENT) affected.push("gradle/verification-metadata.xml");
  return componentResult({
    component: repositoryDependencies[0].coordinate,
    category: "dependency",
    current,
    latestAllowed: allowed,
    latestUpstream: latest,
    lifecycle: "MAVEN_CENTRAL_RELEASE",
    status,
    source: sourceState.source,
    observedAt,
    checksum: null,
    observedMetadataDigest: { algorithm: "SHA-256", value: sourceState.observedDigest },
    ...impactFor("dependency", affected, status !== Status.CURRENT),
    applyPermitted,
    blockerReason,
    reviewReason,
    updateClass: classifyUpdate(current, allowed),
    verificationMetadataUpdateRequired: status === Status.UPDATE_AVAILABLE
  });
}
