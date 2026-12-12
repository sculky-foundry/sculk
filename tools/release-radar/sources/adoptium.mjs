import { compareVersions } from "../version.mjs";
import { ReleaseRadarSourceError, requireUniqueRecords } from "../network.mjs";

const ORIGIN = "https://api.adoptium.net";

function requireArray(value, description) {
  if (!Array.isArray(value)) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `${description} must be an array`);
  return value;
}

function exactVersion(asset) {
  const data = asset?.version_data ?? asset?.version;
  if (!data || !Number.isInteger(data.major) || !Number.isInteger(data.minor) || !Number.isInteger(data.security) || !Number.isInteger(data.build)) {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", "Adoptium asset has incomplete version_data");
  }
  const patch = Number.isInteger(data.patch) && data.patch !== 0 ? `.${data.patch}` : "";
  return `${data.major}.${data.minor}.${data.security}${patch}+${data.build}`;
}

function packageMetadata(asset) {
  const binary = asset?.binary;
  const archive = binary?.package;
  if (!binary || !archive || typeof archive.name !== "string" || !/^[0-9a-f]{64}$/.test(archive.checksum ?? "") || !Number.isSafeInteger(archive.size)) {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", "Adoptium asset has invalid archive metadata");
  }
  return {
    archive: archive.name,
    checksum: { algorithm: "SHA-256", value: archive.checksum },
    size: archive.size,
    downloadUrl: archive.link,
    releaseTimestamp: asset.timestamp ?? binary.updated_at ?? null,
    releaseName: asset.release_name ?? null
  };
}

function selectLatest(assets, feature) {
  const normalized = requireArray(assets, `Adoptium feature ${feature} assets`).map(asset => ({
    asset,
    version: exactVersion(asset),
    feature: (asset.version_data ?? asset.version).major,
    package: packageMetadata(asset)
  }));
  requireUniqueRecords(normalized, item => item.version, `Adoptium feature ${feature}`);
  if (normalized.length === 0) {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Adoptium returned no GA JDK assets for feature ${feature}`);
  }
  return normalized.sort((left, right) => compareVersions(left.version, right.version)).at(-1);
}

function assetsUrl(feature, vendor) {
  const query = new URLSearchParams({
    architecture: "x64",
    heap_size: "normal",
    image_type: "jdk",
    jvm_impl: "hotspot",
    os: "windows",
    project: "jdk",
    vendor
  });
  return `${ORIGIN}/v3/assets/latest/${feature}/hotspot?${query}`;
}

export async function fetchAdoptiumState(network, policy) {
  const feature = policy.featureLine;
  const availableResponse = await network.json(`${ORIGIN}/v3/info/available_releases`);
  const available = availableResponse.value;
  const releases = requireArray(available.available_releases, "Adoptium available_releases")
    .filter(Number.isInteger);
  if (!releases.includes(feature)) {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Adoptium does not list policy feature ${feature} as available`);
  }
  const upstreamFeature = Number.isInteger(available.most_recent_feature_release)
    ? available.most_recent_feature_release
    : Math.max(...releases);
  const allowedResponse = await network.json(assetsUrl(feature, policy.adoptiumVendor));
  const allowed = selectLatest(allowedResponse.value, feature);
  let upstream = allowed;
  if (upstreamFeature !== feature) {
    const upstreamResponse = await network.json(assetsUrl(upstreamFeature, policy.adoptiumVendor));
    upstream = selectLatest(upstreamResponse.value, upstreamFeature);
  }
  return {
    source: ORIGIN,
    observedDigest: allowedResponse.digest,
    availableFeatures: releases.sort((left, right) => left - right),
    allowed,
    upstream,
    mostRecentLts: available.most_recent_lts ?? null
  };
}

export const adoptiumInternals = Object.freeze({ exactVersion, packageMetadata, selectLatest, assetsUrl });
