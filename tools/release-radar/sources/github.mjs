import { compareVersions, parseVersion } from "../version.mjs";
import { ReleaseRadarSourceError, requireUniqueRecords } from "../network.mjs";

const GITHUB = "https://github.com";

function parseReleaseTag(tag) {
  if (typeof tag !== "string") return null;
  const match = /^v?(\d+)(?:\.(\d+))?(?:\.(\d+))?$/.exec(tag);
  if (!match) return null;
  return {
    tag,
    version: `${match[1]}.${match[2] ?? 0}.${match[3] ?? 0}`,
    major: Number(match[1]),
    specificity: match[3] !== undefined ? 3 : match[2] !== undefined ? 2 : 1
  };
}

function parseGitAdvertisement(bytes, repository) {
  const buffer = Buffer.from(bytes);
  const refs = new Map();
  let offset = 0;
  while (offset < buffer.length) {
    if (offset + 4 > buffer.length) {
      throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `GitHub ${repository} advertisement has a truncated packet length`);
    }
    const lengthText = buffer.subarray(offset, offset + 4).toString("ascii");
    if (!/^[0-9a-fA-F]{4}$/.test(lengthText)) {
      throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `GitHub ${repository} advertisement has an invalid packet length`);
    }
    const length = Number.parseInt(lengthText, 16);
    offset += 4;
    if (length === 0 || length === 1 || length === 2) continue;
    if (length < 4 || offset + length - 4 > buffer.length) {
      throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `GitHub ${repository} advertisement has an out-of-bounds packet`);
    }
    let payload = buffer.subarray(offset, offset + length - 4).toString("utf8");
    offset += length - 4;
    if (payload.startsWith("# service=")) continue;
    payload = payload.split("\0", 1)[0].trimEnd();
    const match = /^([0-9a-f]{40}) (refs\/tags\/[^\s]+)$/.exec(payload);
    if (!match) continue;
    const name = match[2].slice("refs/tags/".length);
    if (refs.has(name) && refs.get(name) !== match[1]) {
      throw new ReleaseRadarSourceError("UPSTREAM_AMBIGUITY", `GitHub ${repository} advertised conflicting tag ${name}`);
    }
    refs.set(name, match[1]);
  }
  if (refs.size === 0) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `GitHub ${repository} advertised no tags`);
  return refs;
}

function actionReleasesFromRefs(refs, repository, allowedMajor = null) {
  const releases = [];
  for (const [tag, directSha] of refs) {
    if (tag.endsWith("^{}")) continue;
    const parsed = parseReleaseTag(tag);
    if (!parsed || parsed.specificity < 2) continue;
    const sha = refs.get(`${tag}^{}`) ?? directSha;
    if (!/^[0-9a-f]{40}$/.test(sha)) {
      throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `GitHub ${repository}@${tag} has an invalid commit SHA`);
    }
    releases.push({ ...parsed, sha, publishedAt: null });
  }
  const latestMajor = releases.reduce((maximum, release) => Math.max(maximum, release.major), 0);
  const byVersion = new Map();
  for (const release of releases) {
    const prior = byVersion.get(release.version);
    if (prior
        && prior.sha !== release.sha
        && (allowedMajor === null || release.major === allowedMajor || release.major === latestMajor)) {
      throw new ReleaseRadarSourceError(
        "UPSTREAM_AMBIGUITY",
        `GitHub ${repository} advertised conflicting stable version ${release.version}`
      );
    }
    if (!prior
        || release.specificity > prior.specificity
        || (release.specificity === prior.specificity && release.tag.localeCompare(prior.tag, "en") < 0)) {
      byVersion.set(release.version, release);
    }
  }
  return [...byVersion.values()].sort((left, right) => compareVersions(left.version, right.version));
}

function stableReleases(records, repository) {
  if (!Array.isArray(records)) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `GitHub releases for ${repository} must be an array`);
  const releases = records.filter(record => record?.draft !== true && record?.prerelease !== true).map(record => {
    const parsed = parseReleaseTag(record.tag_name);
    if (!parsed || parsed.specificity < 2) return null;
    if (typeof record.published_at !== "string") {
      throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `GitHub release ${repository}@${record.tag_name} has no publication timestamp`);
    }
    return { ...parsed, publishedAt: record.published_at };
  }).filter(Boolean);
  requireUniqueRecords(releases, release => release.tag, `GitHub ${repository} releases`);
  return releases.sort((left, right) => compareVersions(left.version, right.version));
}

export async function fetchGitHubActionState(network, repository, allowedMajor) {
  if (!/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(repository)) {
    throw new ReleaseRadarSourceError("INTEGRITY_FAILURE", `Invalid GitHub action repository identity: ${repository}`);
  }
  const releasesUrl = `${GITHUB}/${repository}.git/info/refs?service=git-upload-pack`;
  const response = await network.bytes(releasesUrl);
  const releases = actionReleasesFromRefs(parseGitAdvertisement(response.bytes, repository), repository, allowedMajor);
  if (releases.length === 0) {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `GitHub ${repository} has no stable semantic releases`);
  }
  const allowed = releases.filter(release => release.major === allowedMajor).at(-1);
  if (!allowed) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `GitHub ${repository} has no stable v${allowedMajor} release`);
  const upstream = releases.at(-1);
  return {
    source: releasesUrl,
    observedDigest: response.digest,
    releases,
    allowed,
    upstream
  };
}

export async function fetchRunnerImageState(network) {
  const repository = "actions/runner-images";
  const url = `${GITHUB}/${repository}.git/info/refs?service=git-upload-pack`;
  const response = await network.bytes(url);
  const refs = parseGitAdvertisement(response.bytes, repository);
  const candidates = [...refs.keys()].filter(tag => !tag.endsWith("^{}")).map(tag => {
    const match = /(\d{8})\.(\d+)$/.exec(tag);
    return match ? { tag, date: Number(match[1]), build: Number(match[2]) } : null;
  }).filter(Boolean).sort((left, right) => left.date - right.date || left.build - right.build || left.tag.localeCompare(right.tag, "en"));
  const latest = candidates.at(-1);
  if (!latest) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", "GitHub runner-images advertised no dated image tags");
  return { source: url, observedDigest: response.digest, tag: latest.tag, publishedAt: null };
}

export const githubInternals = Object.freeze({ parseReleaseTag, stableReleases, parseGitAdvertisement, actionReleasesFromRefs });
