import { ReleaseRadarSourceError, requireUniqueRecords } from "../network.mjs";
import { compareVersions, parseVersion } from "../version.mjs";

export const PreviewStage = Object.freeze({
  SNAPSHOT: "SNAPSHOT",
  PRE_RELEASE: "PRE_RELEASE",
  RELEASE_CANDIDATE: "RELEASE_CANDIDATE"
});

const STAGE_RANK = Object.freeze({
  [PreviewStage.SNAPSHOT]: 1,
  [PreviewStage.PRE_RELEASE]: 2,
  [PreviewStage.RELEASE_CANDIDATE]: 3
});

const MANIFEST_URL = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";

export function parsePreviewIdentity(id) {
  if (typeof id !== "string") return null;
  const patterns = [
    { expression: /^(.+?)-snapshot-?(\d+)$/i, stage: PreviewStage.SNAPSHOT },
    { expression: /^(.+?)-(?:pre|pre-release)-?(\d+)$/i, stage: PreviewStage.PRE_RELEASE },
    { expression: /^(.+?)-(?:rc|release-candidate)-?(\d+)$/i, stage: PreviewStage.RELEASE_CANDIDATE }
  ];
  for (const { expression, stage } of patterns) {
    const match = expression.exec(id);
    if (match) {
      return { id, releaseLine: match[1], stage, rank: STAGE_RANK[stage], sequence: Number(match[2]) };
    }
  }
  return null;
}

function normalizeEntry(entry, index) {
  if (!entry
      || typeof entry.id !== "string"
      || typeof entry.type !== "string"
      || typeof entry.url !== "string"
      || !/^[0-9a-f]{40}$/.test(entry.sha1 ?? "")) {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", "Minecraft version manifest contains an invalid entry");
  }
  return { ...entry, upstreamIndex: index, preview: entry.type === "snapshot" ? parsePreviewIdentity(entry.id) : null };
}

function newestWithinStage(entries) {
  return [...entries].sort((left, right) => {
    if (left.preview.sequence !== right.preview.sequence) return left.preview.sequence - right.preview.sequence;
    const leftTime = Date.parse(left.releaseTime ?? left.time ?? 0);
    const rightTime = Date.parse(right.releaseTime ?? right.time ?? 0);
    if (leftTime !== rightTime) return leftTime - rightTime;
    return right.upstreamIndex - left.upstreamIndex;
  }).at(-1);
}

export function selectPreviewCandidate(entries, releaseLine) {
  const sameLine = entries.filter(entry => entry.preview?.releaseLine === releaseLine);
  if (sameLine.length === 0) return { candidate: null, sameLine: [], stages: {} };
  const stages = {};
  for (const stage of Object.values(PreviewStage)) {
    stages[stage] = sameLine.filter(entry => entry.preview.stage === stage);
  }
  const selectedStage = Object.values(PreviewStage)
    .filter(stage => stages[stage].length > 0)
    .sort((left, right) => STAGE_RANK[left] - STAGE_RANK[right])
    .at(-1);
  return { candidate: newestWithinStage(stages[selectedStage]), sameLine, stages };
}

export function comparePreview(candidate, tracked) {
  if (!candidate || !tracked) return 0;
  if (candidate.rank !== tracked.rank) return candidate.rank - tracked.rank;
  return candidate.sequence - tracked.sequence;
}

export function previewTransition(tracked, candidate) {
  if (!tracked || !candidate || comparePreview(candidate, tracked) <= 0) return null;
  if (tracked.stage === PreviewStage.SNAPSHOT && candidate.stage === PreviewStage.SNAPSHOT) return "SNAPSHOT_ADVANCE";
  if (tracked.stage === PreviewStage.SNAPSHOT && candidate.stage === PreviewStage.PRE_RELEASE) return "SNAPSHOT_TO_PRE_RELEASE";
  if (tracked.stage === PreviewStage.SNAPSHOT && candidate.stage === PreviewStage.RELEASE_CANDIDATE) return "SNAPSHOT_TO_RELEASE_CANDIDATE";
  if (tracked.stage === PreviewStage.PRE_RELEASE && candidate.stage === PreviewStage.PRE_RELEASE) return "PRE_RELEASE_ADVANCE";
  if (tracked.stage === PreviewStage.PRE_RELEASE && candidate.stage === PreviewStage.RELEASE_CANDIDATE) return "PRE_RELEASE_TO_RELEASE_CANDIDATE";
  if (tracked.stage === PreviewStage.RELEASE_CANDIDATE && candidate.stage === PreviewStage.RELEASE_CANDIDATE) return "RELEASE_CANDIDATE_ADVANCE";
  return null;
}

function bestOtherLines(entries, trackedLine) {
  const trackedVersion = parseVersion(trackedLine);
  const byLine = new Map();
  for (const entry of entries) {
    const line = entry.preview?.releaseLine;
    if (!line || line === trackedLine) continue;
    const candidateVersion = parseVersion(line);
    if (!trackedVersion || !candidateVersion || compareVersions(candidateVersion, trackedVersion) <= 0) continue;
    const list = byLine.get(line) ?? [];
    list.push(entry);
    byLine.set(line, list);
  }
  return [...byLine].map(([releaseLine, lineEntries]) => ({
    releaseLine,
    ...selectPreviewCandidate(lineEntries, releaseLine).candidate
  })).sort((left, right) => {
    const time = Date.parse(right.releaseTime ?? right.time ?? 0) - Date.parse(left.releaseTime ?? left.time ?? 0);
    return time || left.releaseLine.localeCompare(right.releaseLine, "en");
  });
}

export function analyzeMinecraftManifest(manifest, trackedReleaseLine) {
  if (!manifest || typeof manifest !== "object" || !Array.isArray(manifest.versions) || typeof manifest.latest?.release !== "string") {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", "Minecraft version manifest is malformed");
  }
  const entries = manifest.versions.map(normalizeEntry);
  requireUniqueRecords(entries, entry => entry.id, "Minecraft version manifest");
  const previewEntries = entries.filter(entry => entry.type === "snapshot" && entry.preview);
  const stableEntries = entries.filter(entry => entry.type === "release");
  const selection = selectPreviewCandidate(previewEntries, trackedReleaseLine);
  return {
    entries,
    previewEntries,
    stableEntries,
    latestStable: entries.find(entry => entry.id === manifest.latest.release) ?? null,
    latestSnapshot: entries.find(entry => entry.id === manifest.latest.snapshot) ?? null,
    candidate: selection.candidate,
    sameLine: selection.sameLine,
    stages: selection.stages,
    otherLines: bestOtherLines(previewEntries, trackedReleaseLine)
  };
}

export async function fetchMinecraftVersionMetadata(network, entry) {
  if (!entry) return null;
  const response = await network.json(entry.url);
  network.verifyDigest(response.bytes, "sha1", entry.sha1);
  const metadata = response.value;
  if (!metadata
      || metadata.id !== entry.id
      || metadata.type !== entry.type
      || typeof metadata.javaVersion?.majorVersion !== "number"
      || !metadata.downloads) {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Minecraft metadata for ${entry.id} is malformed or conflicting`);
  }
  const downloads = {};
  for (const side of ["client", "server"]) {
    const download = metadata.downloads[side];
    if (!download || !/^[0-9a-f]{40}$/.test(download.sha1 ?? "") || !Number.isSafeInteger(download.size) || typeof download.url !== "string") {
      throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Minecraft ${entry.id} has invalid ${side} artefact metadata`);
    }
    downloads[side] = { sha1: download.sha1, size: download.size, url: download.url };
  }
  return {
    id: metadata.id,
    type: metadata.type,
    javaMajor: metadata.javaVersion.majorVersion,
    downloads,
    source: entry.url,
    observedDigest: response.digest
  };
}

export async function fetchMinecraftState(network, trackedReleaseLine) {
  const response = await network.json(MANIFEST_URL);
  return { source: MANIFEST_URL, observedDigest: response.digest, ...analyzeMinecraftManifest(response.value, trackedReleaseLine) };
}

export const minecraftInternals = Object.freeze({ STAGE_RANK, newestWithinStage, bestOtherLines, normalizeEntry });
