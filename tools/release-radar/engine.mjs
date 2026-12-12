import { MutationPlan, executeMutationPlan } from "./apply.mjs";
import { analyzeAction, analyzeRunnerImages } from "./analyzers/actions.mjs";
import { analyzeDependency } from "./analyzers/dependencies.mjs";
import { analyzeMinecraft } from "./analyzers/minecraft.mjs";
import { analyzeGradle, analyzeJdk, analyzeNode } from "./analyzers/toolchain.mjs";
import { createNetworkClient } from "./network.mjs";
import { loadPolicy, POLICY_PATH } from "./policy.mjs";
import { discoverRepositoryState } from "./repository-state.mjs";
import { sortResults, summarize, unavailableResult } from "./result.mjs";
import { fetchAdoptiumState } from "./sources/adoptium.mjs";
import { fetchGitHubActionState, fetchRunnerImageState } from "./sources/github.mjs";
import { fetchGradleState } from "./sources/gradle.mjs";
import { fetchMavenDependency } from "./sources/maven-central.mjs";
import { fetchMinecraftState, fetchMinecraftVersionMetadata } from "./sources/minecraft.mjs";
import { fetchNodeState } from "./sources/node.mjs";

const VALID_SCOPES = new Set([
  "all",
  "toolchain",
  "dependencies",
  "actions",
  "minecraft",
  "minecraft-stable",
  "minecraft-preview"
]);

function includes(scope, group) {
  if (scope === "all" || scope === group) return true;
  if (group === "minecraft" && scope.startsWith("minecraft-")) return true;
  return false;
}

function groupBy(values, keyFunction) {
  const groups = new Map();
  for (const value of values) {
    const key = keyFunction(value);
    const group = groups.get(key) ?? [];
    group.push(value);
    groups.set(key, group);
  }
  return groups;
}

async function capture(action, onError) {
  try {
    return await action();
  } catch (error) {
    return onError(error);
  }
}

export async function runReleaseRadar(options) {
  if (!VALID_SCOPES.has(options.scope)) throw new Error(`Unknown Release Radar scope: ${options.scope}`);
  const observedAt = options.observedAt ?? new Date().toISOString();
  const policy = options.policy ?? await loadPolicy(options.workspace);
  const repository = options.repository ?? await discoverRepositoryState(options.workspace);
  const network = options.network ?? createNetworkClient(policy.network, options.networkOptions);
  const mutationPlan = new MutationPlan(repository.workspace, policy.apply.allowedFiles);
  const results = [];
  let minecraftReport = null;

  if (includes(options.scope, "toolchain")) {
    const jdk = await capture(
      () => fetchAdoptiumState(network, policy.toolchain.jdk),
      error => ({ error })
    );
    results.push(jdk.error
      ? unavailableResult({ component: "Eclipse Temurin JDK", category: "toolchain", source: "https://api.adoptium.net", observedAt, error: jdk.error, affectedFiles: repository.java.pins.map(pin => pin.path) })
      : analyzeJdk(repository, jdk, policy.toolchain.jdk, observedAt));

    const gradle = await capture(
      () => fetchGradleState(network, policy.toolchain.gradle),
      error => ({ error })
    );
    results.push(gradle.error
      ? unavailableResult({ component: "Gradle wrapper", category: "toolchain", source: "https://services.gradle.org/versions/all", observedAt, error: gradle.error, affectedFiles: ["build.gradle.kts", "gradle/wrapper/gradle-wrapper.properties"] })
      : await analyzeGradle(repository, gradle, policy.toolchain.gradle, observedAt, mutationPlan, network));

    const node = await capture(
      () => fetchNodeState(network, policy.toolchain.node, observedAt),
      error => ({ error })
    );
    if (node.error) {
      for (const component of ["Node.js production LTS", "Node.js minimum supported line"]) {
        results.push(unavailableResult({ component, category: "toolchain", source: "https://nodejs.org/dist/index.json", observedAt, error: node.error, affectedFiles: repository.node.pins.map(pin => pin.path) }));
      }
    } else {
      results.push(...analyzeNode(repository, node, policy.toolchain.node, observedAt, mutationPlan));
    }
  }

  if (includes(options.scope, "dependencies")) {
    const groups = groupBy(repository.dependencies, dependency => dependency.coordinate);
    for (const [coordinate, dependencies] of [...groups].sort(([left], [right]) => left.localeCompare(right, "en"))) {
      const source = await capture(() => fetchMavenDependency(network, dependencies[0]), error => ({ error }));
      results.push(source.error
        ? unavailableResult({ component: coordinate, category: "dependency", source: "https://repo1.maven.org", observedAt, error: source.error, affectedFiles: dependencies.map(dependency => dependency.path) })
        : analyzeDependency(dependencies, source, policy.dependencies, observedAt, mutationPlan));
    }
  }

  if (includes(options.scope, "actions")) {
    const groups = groupBy(repository.actions, action => action.repository);
    for (const [repositoryName, occurrences] of [...groups].sort(([left], [right]) => left.localeCompare(right, "en"))) {
      const majorMatch = /^v(\d+)/.exec(occurrences[0].versionComment ?? "");
      if (!majorMatch) {
        results.push(unavailableResult({ component: repositoryName, category: "github-action", source: `https://api.github.com/repos/${repositoryName}`, observedAt, error: { kind: "SCHEMA_FAILURE", message: "missing adjacent major version comment" }, affectedFiles: occurrences.map(occurrence => occurrence.path) }));
        continue;
      }
      const source = await capture(() => fetchGitHubActionState(network, repositoryName, Number(majorMatch[1])), error => ({ error }));
      results.push(source.error
        ? unavailableResult({ component: repositoryName, category: "github-action", source: `https://api.github.com/repos/${repositoryName}`, observedAt, error: source.error, affectedFiles: occurrences.map(occurrence => occurrence.path) })
        : analyzeAction(occurrences, source, policy.github.actions, observedAt, mutationPlan));
    }
    const runners = await capture(() => fetchRunnerImageState(network), error => ({ error }));
    results.push(runners.error
      ? unavailableResult({ component: "GitHub-hosted runner images", category: "github-runner", source: "https://api.github.com/repos/actions/runner-images", observedAt, error: runners.error, affectedFiles: repository.runners.map(runner => runner.path) })
      : analyzeRunnerImages(repository, runners, observedAt));
  }

  const trackedPreview = repository.minecraft.trackedPreview;
  if (options.scope === "minecraft-preview" && !trackedPreview) {
    minecraftReport = { channel: "STABLE", trackedExactPreview: null, selectionReason: "No Sculk Preview is configured." };
  } else if (includes(options.scope, "minecraft")) {
    const trackedLine = trackedPreview?.id ?? repository.minecraft.recommendedStable.id;
    const minecraft = await capture(() => fetchMinecraftState(network, trackedLine), error => ({ error }));
    if (minecraft.error) {
      if (trackedPreview && options.scope !== "minecraft-stable") {
        results.push(unavailableResult({ component: "Minecraft preview channel", category: "minecraft-preview", source: "https://piston-meta.mojang.com", observedAt, error: minecraft.error, affectedFiles: ["manifests/supported-versions.json", "patches/**"] }));
      }
      if (options.scope !== "minecraft-preview") {
        results.push(unavailableResult({ component: "Minecraft stable channel", category: "minecraft-stable", source: "https://piston-meta.mojang.com", observedAt, error: minecraft.error, affectedFiles: ["manifests/supported-versions.json", "patches/**"] }));
      }
    } else {
      const ids = new Set([
        trackedPreview?.officialSourceVersion,
        trackedPreview ? minecraft.candidate?.id : null,
        minecraft.latestStable?.id,
        ...repository.minecraft.stableVersions.map(version => version.officialSourceVersion ?? version.id)
      ].filter(Boolean));
      const metadata = new Map();
      for (const id of ids) {
        const entry = minecraft.entries.find(candidate => candidate.id === id);
        if (!entry) {
          results.push(unavailableResult({
            component: `Minecraft metadata ${id}`,
            category: "minecraft-metadata",
            source: minecraft.source,
            observedAt,
            error: { kind: "SCHEMA_FAILURE", message: `Minecraft manifest does not contain required version ${id}` },
            affectedFiles: []
          }));
          continue;
        }
        const value = await capture(() => fetchMinecraftVersionMetadata(network, entry), error => ({ error }));
        if (value.error) {
          results.push(unavailableResult({ component: `Minecraft metadata ${id}`, category: "minecraft-metadata", source: entry.url, observedAt, error: value.error, affectedFiles: [] }));
        } else {
          metadata.set(id, value);
        }
      }
      const analyzed = analyzeMinecraft(repository, minecraft, metadata, policy.minecraft, observedAt, mutationPlan);
      minecraftReport = analyzed.report;
      const selected = analyzed.results.filter(result => {
        if (options.scope === "minecraft-stable") return result.category === "minecraft-stable";
        if (options.scope === "minecraft-preview") return result.category === "minecraft-preview";
        return true;
      });
      results.push(...selected);
    }
  }

  const orderedResults = sortResults(results);
  const unavailable = orderedResults.some(result => ["UPSTREAM_UNAVAILABLE", "UPSTREAM_INVALID"].includes(result.status));
  const applyBlocked = options.mode === "apply" && unavailable;
  const apply = applyBlocked
    ? { mode: options.mode, changedFiles: [], mutations: [], blocked: true, blockerReason: "Controlled apply requires every selected official upstream to be available and valid" }
    : { ...(await executeMutationPlan(mutationPlan, options.mode)), blocked: false, blockerReason: null };
  return {
    schemaVersion: 1,
    tool: "sculk-release-radar",
    product: "Sculk 1.0.0",
    mode: options.mode,
    scope: options.scope,
    observedAt,
    policy: POLICY_PATH,
    results: orderedResults,
    summary: summarize(orderedResults),
    minecraft: minecraftReport,
    apply,
    sourceIdentity: {
      trackedMutationChangesCanonicalSourceIdentity: policy.impact.trackedMutationChangesCanonicalSourceIdentity,
      historicalFreezeCommit: policy.impact.historicalFreezeCommit,
      historicalCanonicalSourceIdentity: policy.impact.historicalCanonicalSourceIdentity,
      historicalIdentityCurrent: false
    }
  };
}

export const engineInternals = Object.freeze({ includes, groupBy, VALID_SCOPES });
