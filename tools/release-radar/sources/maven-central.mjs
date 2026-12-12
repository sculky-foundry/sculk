import { compareVersions, parseVersion } from "../version.mjs";
import { ReleaseRadarSourceError, requireUniqueRecords } from "../network.mjs";

const ORIGIN = "https://repo1.maven.org";

function decodeXml(value) {
  return value.replaceAll("&lt;", "<").replaceAll("&gt;", ">").replaceAll("&amp;", "&").replaceAll("&quot;", '"').replaceAll("&apos;", "'");
}

function oneTag(xml, tag, required = true) {
  const matches = [...xml.matchAll(new RegExp(`<${tag}>([^<]*)<\\/${tag}>`, "g"))].map(match => decodeXml(match[1].trim()));
  if (matches.length === 0 && !required) return null;
  if (matches.length !== 1) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Maven metadata must contain exactly one <${tag}>`);
  return matches[0];
}

export function parseMavenMetadata(xml, expectedGroup, expectedArtifact) {
  if (typeof xml !== "string" || !xml.includes("<metadata")) {
    throw new ReleaseRadarSourceError("SCHEMA_FAILURE", "Maven metadata is malformed");
  }
  const group = oneTag(xml, "groupId");
  const artifact = oneTag(xml, "artifactId");
  if (group !== expectedGroup || artifact !== expectedArtifact) {
    throw new ReleaseRadarSourceError("INTEGRITY_FAILURE", `Maven metadata identity mismatch: expected ${expectedGroup}:${expectedArtifact}, found ${group}:${artifact}`);
  }
  const versionsBlock = /<versions>([\s\S]*?)<\/versions>/.exec(xml)?.[1];
  if (!versionsBlock) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", "Maven metadata has no versions list");
  const versions = [...versionsBlock.matchAll(/<version>([^<]+)<\/version>/g)].map(match => decodeXml(match[1].trim()));
  requireUniqueRecords(versions, version => version, `Maven ${group}:${artifact} versions`);
  const stable = versions.filter(version => parseVersion(version)?.prerelease === null);
  if (stable.length === 0) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Maven ${group}:${artifact} has no parseable stable versions`);
  return stable.sort(compareVersions);
}

export function mavenMetadataUrl(group, artifact) {
  const groupPath = group.split(".").map(encodeURIComponent).join("/");
  return `${ORIGIN}/maven2/${groupPath}/${encodeURIComponent(artifact)}/maven-metadata.xml`;
}

export async function fetchMavenDependency(network, dependency) {
  const url = mavenMetadataUrl(dependency.group, dependency.artifact);
  const response = await network.text(url);
  const versions = parseMavenMetadata(response.value, dependency.group, dependency.artifact);
  const current = parseVersion(dependency.version);
  if (!current) throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `Repository dependency has non-semantic version ${dependency.coordinate}:${dependency.version}`);
  const allowed = versions.filter(version => parseVersion(version).major === current.major).at(-1) ?? dependency.version;
  return {
    source: url,
    observedDigest: response.digest,
    versions,
    allowed,
    upstream: versions.at(-1)
  };
}
