import { compareVersions, parseVersion } from "../version.mjs";
import { ReleaseRadarSourceError, requireUniqueRecords } from "../network.mjs";

const VERSIONS_URL = "https://services.gradle.org/versions/all";

function releaseVersion(value) {
  if (!value || typeof value.version !== "string" || !parseVersion(value.version)) {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", "Gradle release record has an invalid version");
  }
  return { value, version: value.version };
}

function normalizeRelease(value) {
  for (const field of ["downloadUrl", "checksum", "wrapperChecksum"]) {
    if (typeof value[field] !== "string") {
      throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Gradle ${value.version} is missing ${field}`);
    }
  }
  if (!/^[0-9a-f]{64}$/.test(value.checksum) || !/^[0-9a-f]{64}$/.test(value.wrapperChecksum)) {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Gradle ${value.version} has malformed SHA-256 metadata`);
  }
  return {
    version: value.version,
    downloadUrl: value.downloadUrl,
    distributionChecksum: value.checksum,
    wrapperChecksum: value.wrapperChecksum,
    checksumUrl: value.checksumUrl ?? null,
    wrapperChecksumUrl: value.wrapperChecksumUrl ?? null,
    buildTime: value.buildTime ?? null,
    current: value.current === true
  };
}

export function analyzeGradleReleases(records, allowedMajor) {
  if (!Array.isArray(records)) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", "Gradle releases must be an array");
  const stable = records.filter(record =>
    record?.released === true
    && record?.snapshot !== true
    && record?.nightly !== true
    && record?.releaseNightly !== true
    && record?.activeRc !== true
    && !record?.rcFor
    && !record?.milestoneFor
    && record?.broken !== true
    && parseVersion(record?.version)?.prerelease === null
  ).map(releaseVersion);
  requireUniqueRecords(stable, release => release.version, "Gradle stable releases");
  if (stable.length === 0) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", "Gradle returned no stable releases");
  const ordered = stable.sort((left, right) => compareVersions(left.version, right.version));
  const allowedRecord = ordered.filter(release => parseVersion(release.version).major === allowedMajor).at(-1);
  const upstreamRecord = ordered.at(-1);
  const allowed = allowedRecord ? normalizeRelease(allowedRecord.value) : null;
  if (!allowed) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Gradle returned no stable release in major ${allowedMajor}`);
  return { allowed, upstream: normalizeRelease(upstreamRecord.value), stable: ordered.map(release => release.version) };
}

export async function fetchGradleState(network, policy) {
  const response = await network.json(VERSIONS_URL);
  return { source: VERSIONS_URL, observedDigest: response.digest, ...analyzeGradleReleases(response.value, policy.allowedMajor) };
}
