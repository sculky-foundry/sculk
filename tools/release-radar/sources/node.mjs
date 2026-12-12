import { compareVersions, normalizeNumericVersion, parseVersion } from "../version.mjs";
import { ReleaseRadarSourceError, requireUniqueRecords } from "../network.mjs";

const INDEX_URL = "https://nodejs.org/dist/index.json";
const SCHEDULE_URL = "https://raw.githubusercontent.com/nodejs/Release/main/schedule.json";

function parseDate(value, description) {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(value)) {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `${description} has invalid date ${value}`);
  }
  const date = new Date(`${value}T00:00:00.000Z`);
  if (Number.isNaN(date.valueOf())) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `${description} has invalid date ${value}`);
  return date;
}

function lifecycleFor(major, schedule, observedAt, approachingDays) {
  const entry = schedule[`v${major}`];
  if (!entry) return { state: "UNKNOWN", end: null, daysUntilEnd: null };
  const now = new Date(observedAt);
  const end = parseDate(entry.end, `Node ${major} end`);
  const maintenance = entry.maintenance ? parseDate(entry.maintenance, `Node ${major} maintenance`) : null;
  const lts = entry.lts ? parseDate(entry.lts, `Node ${major} LTS`) : null;
  const daysUntilEnd = Math.ceil((end - now) / 86_400_000);
  let state;
  if (now >= end) state = "EOL";
  else if (maintenance && now >= maintenance) state = "MAINTENANCE_LTS";
  else if (lts && now >= lts) state = "ACTIVE_LTS";
  else state = "CURRENT";
  return { state, end: entry.end, daysUntilEnd, approaching: daysUntilEnd >= 0 && daysUntilEnd <= approachingDays };
}

export function analyzeNodeReleases(index, schedule, policy, observedAt) {
  if (!Array.isArray(index)) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", "Node distribution index must be an array");
  if (!schedule || typeof schedule !== "object" || Array.isArray(schedule)) {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", "Node lifecycle schedule must be an object");
  }
  const releases = index.map(record => {
    const version = normalizeNumericVersion(record?.version ?? "");
    const parsed = parseVersion(version);
    if (!parsed || parsed.prerelease) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Node index has invalid stable version ${record?.version}`);
    if (typeof record.date !== "string" || !(record.lts === false || typeof record.lts === "string")) {
      throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Node ${version} has invalid lifecycle metadata`);
    }
    return { version, major: parsed.major, date: record.date, lts: record.lts, security: record.security === true };
  });
  requireUniqueRecords(releases, release => release.version, "Node distribution index");
  const byMajor = new Map();
  for (const release of releases.sort((left, right) => compareVersions(left.version, right.version))) {
    byMajor.set(release.major, release);
  }
  const allowedLines = policy.supportedLtsLines
    .map(major => ({ major, release: byMajor.get(major), lifecycle: lifecycleFor(major, schedule, observedAt, policy.eolApproachingDays) }))
    .filter(item => item.release
      && item.release.lts !== false
      && ["ACTIVE_LTS", "MAINTENANCE_LTS"].includes(item.lifecycle.state));
  if (allowedLines.length === 0) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", "No policy-supported Node LTS line has a release");
  const latestAllowedLine = allowedLines.sort((left, right) => left.major - right.major).at(-1);
  const oldestAllowedLine = allowedLines[0];
  const upstream = releases.sort((left, right) => compareVersions(left.version, right.version)).at(-1);
  return {
    byMajor,
    latestAllowedLine,
    oldestAllowedLine,
    upstream,
    lifecycleFor: major => lifecycleFor(major, schedule, observedAt, policy.eolApproachingDays)
  };
}

export async function fetchNodeState(network, policy, observedAt) {
  const [indexResponse, scheduleResponse] = await Promise.all([
    network.json(INDEX_URL),
    network.json(SCHEDULE_URL)
  ]);
  return {
    source: INDEX_URL,
    lifecycleSource: SCHEDULE_URL,
    observedDigest: indexResponse.digest,
    lifecycleDigest: scheduleResponse.digest,
    ...analyzeNodeReleases(indexResponse.value, scheduleResponse.value, policy, observedAt)
  };
}

export const nodeInternals = Object.freeze({ lifecycleFor });
