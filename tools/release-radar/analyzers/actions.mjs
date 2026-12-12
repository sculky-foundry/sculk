import { Status, componentResult } from "../result.mjs";
import { compareVersions } from "../version.mjs";
import { impactFor } from "./impact.mjs";

function majorFromComment(comment) {
  const match = /^v(\d+)(?:\.\d+(?:\.\d+)?)?$/.exec(comment ?? "");
  return match ? Number(match[1]) : null;
}

export function analyzeAction(occurrences, sourceState, policy, observedAt, mutationPlan) {
  const repositoryName = occurrences[0].repository;
  const shas = [...new Set(occurrences.map(occurrence => occurrence.reference))];
  const majors = [...new Set(occurrences.map(occurrence => majorFromComment(occurrence.versionComment)))];
  if (shas.length !== 1 || majors.length !== 1 || majors[0] === null) {
    throw new Error(`${repositoryName} has conflicting SHA pins or missing/conflicting version comments`);
  }
  const current = shas[0];
  const allowed = sourceState.allowed;
  const upstream = sourceState.upstream;
  const currentReleases = sourceState.releases
    .filter(release => release.major === majors[0] && release.sha === current)
    .sort((left, right) => compareVersions(left.version, right.version));
  const exactCommentsValid = occurrences.every(occurrence => {
    if (!/^v\d+\.\d+(?:\.\d+)?$/.test(occurrence.versionComment ?? "")) return true;
    return sourceState.releases.some(release => release.tag === occurrence.versionComment && release.sha === current);
  });
  let status;
  let blockerReason = null;
  if (currentReleases.length === 0 || !exactCommentsValid) {
    status = Status.UNVERIFIED;
    blockerReason = currentReleases.length === 0
      ? `Pinned commit ${current} is not an advertised stable v${majors[0]} release`
      : "Exact action version comment does not resolve to the pinned commit";
  } else {
    const comparison = compareVersions(allowed.version, currentReleases.at(-1).version);
    status = comparison > 0
      ? Status.UPDATE_AVAILABLE
      : comparison === 0 && current === allowed.sha
        ? Status.CURRENT
        : Status.POLICY_VIOLATION;
    if (status === Status.POLICY_VIOLATION) {
      blockerReason = `Latest allowed ${allowed.tag} would not advance pinned ${currentReleases.at(-1).tag}`;
    }
  }
  const applyPermitted = status === Status.UPDATE_AVAILABLE && policy.sameMajor === "apply-allowed";
  if (applyPermitted) {
    const byFile = new Map();
    for (const occurrence of occurrences) {
      const key = JSON.stringify([occurrence.path, occurrence.action, occurrence.versionComment]);
      const entry = byFile.get(key) ?? { occurrence, count: 0 };
      entry.count += 1;
      byFile.set(key, entry);
    }
    for (const { occurrence, count } of byFile.values()) {
      mutationPlan.replace(
        occurrence.path,
        `${occurrence.action}@${current} # ${occurrence.versionComment}`,
        `${occurrence.action}@${allowed.sha} # ${allowed.tag}`,
        `Advance ${repositoryName} to immutable ${allowed.tag} commit and synchronise its adjacent version comment`,
        count
      );
    }
  }
  return componentResult({
    component: repositoryName,
    category: "github-action",
    current: `${current} (${occurrences[0].versionComment})`,
    latestAllowed: `${allowed.sha} (${allowed.tag})`,
    latestUpstream: `${upstream.sha} (${upstream.tag})`,
    lifecycle: "STABLE_RELEASE",
    status,
    source: sourceState.source,
    observedAt,
    checksum: { algorithm: "GIT_COMMIT_SHA-1", value: allowed.sha },
    releaseTimestamp: allowed.publishedAt,
    ...impactFor("action", occurrences.map(occurrence => occurrence.path), status !== Status.CURRENT),
    applyPermitted,
    blockerReason,
    reviewReason: upstream.major !== majors[0]
      ? `${upstream.tag} crosses the pinned action major v${majors[0]} and requires review`
      : null
  });
}

export function analyzeRunnerImages(repository, sourceState, observedAt) {
  const aliases = [...new Set(repository.runners.map(runner => runner.value))].sort();
  const mutable = aliases.filter(alias => /-latest$/.test(alias) || alias.includes("${{"));
  return componentResult({
    component: "GitHub-hosted runner images",
    category: "github-runner",
    current: aliases.join(", "),
    latestAllowed: "report-only",
    latestUpstream: sourceState.tag,
    lifecycle: mutable.length > 0 ? "MUTABLE_ALIASES_PRESENT" : "PINNED_LABELS",
    status: Status.UNVERIFIED,
    source: sourceState.source,
    observedAt,
    checksum: null,
    releaseTimestamp: sourceState.publishedAt,
    ...impactFor("action", repository.runners.map(runner => runner.path), false),
    applyPermitted: false,
    reviewReason: mutable.length > 0
      ? `Mutable or matrix runner labels require owner review and are not rewritten in MVP: ${mutable.join(", ")}`
      : "Runner image lifecycle is report-only in MVP"
  });
}

export const actionsInternals = Object.freeze({ majorFromComment });
