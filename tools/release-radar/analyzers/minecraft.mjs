import { Status, componentResult } from "../result.mjs";
import { impactFor } from "./impact.mjs";
import { aggregateCompatibility, classifyLiveComponent, Compatibility } from "./minecraft-compatibility.mjs";
import { comparePreview, parsePreviewIdentity, previewTransition, PreviewStage } from "../sources/minecraft.mjs";

function selectionReason(candidate, stages, releaseLine) {
  if (!candidate) return `No parseable preview versions were discovered for tracked release line ${releaseLine}`;
  const present = Object.entries(stages).filter(([, entries]) => entries.length > 0).map(([stage]) => stage);
  if (present.length > 1) {
    return `${candidate.preview.stage} won because preview maturity precedence is RELEASE_CANDIDATE > PRE_RELEASE > SNAPSHOT within ${releaseLine}; upstream ordering selected ${candidate.id} within that stage`;
  }
  return `${candidate.id} is the newest authoritative upstream entry within the highest present ${candidate.preview.stage} stage for ${releaseLine}`;
}

function stageInventory(stages) {
  return Object.fromEntries(Object.values(PreviewStage).map(stage => [stage, (stages[stage] ?? []).map(entry => entry.id)]));
}

function adaptersForPreview(repository) {
  const id = repository.minecraft.trackedPreview.id;
  return adaptersForVersion(repository, id);
}

function adaptersForVersion(repository, id) {
  const adapters = repository.minecraft.adapters.filter(adapter => adapter.minecraftVersion === id);
  const expected = ["client-frontend", "dedicated-logical-server", "integrated-logical-server"];
  const actual = adapters.map(adapter => adapter.component).sort();
  if (JSON.stringify(actual) !== JSON.stringify(expected)) {
    throw new Error(`Minecraft ${id} must resolve exactly the three logical component families`);
  }
  return adapters;
}

function compatibilityMap(components) {
  return Object.fromEntries(components.map(component => [component.component, component]));
}

function planMetadataOnlyPreview(repository, candidate, candidateMetadata, mutationPlan) {
  const preview = repository.minecraft.trackedPreview;
  const oldSource = preview.officialSourceVersion;
  const newSource = candidate.id;
  const supportedCount = repository.minecraft.supportedVersionsText.split(oldSource).length - 1;
  mutationPlan.replace("manifests/supported-versions.json", oldSource, newSource, `Advance tracked Minecraft preview metadata to ${newSource}`, supportedCount);
  const validationCount = repository.minecraft.validationStatusText.split(oldSource).length - 1;
  mutationPlan.replace("manifests/validation-status.json", oldSource, newSource, `Invalidate preview validation identity for ${newSource}`, validationCount);
  for (const adapter of adaptersForPreview(repository)) {
    const sideArtifact = candidateMetadata.downloads[adapter.side];
    const sourceCount = adapter.patchSetText.split(oldSource).length - 1;
    mutationPlan.replace(adapter.patchSetPath, oldSource, newSource, `Advance ${adapter.component} official preview identity`, sourceCount);
    mutationPlan.replace(adapter.patchSetPath, adapter.patchSet.expectedOfficialJarSha1, sideArtifact.sha1, `Update ${adapter.component} official artefact SHA-1`);
    mutationPlan.replace(adapter.patchSetPath, String(adapter.patchSet.expectedOfficialJarSize), String(sideArtifact.size), `Update ${adapter.component} official artefact size`);
    const runtimeCount = adapter.runtime.split(oldSource).length - 1;
    if (runtimeCount > 0) mutationPlan.replace(adapter.runtimePath, oldSource, newSource, `Advance ${adapter.component} runtime source metadata`, runtimeCount);
  }
}

function analyzePreview(repository, upstream, metadata, policy, observedAt, mutationPlan) {
  const results = [];
  const preview = repository.minecraft.trackedPreview;
  const trackedExact = preview.officialSourceVersion;
  const trackedIdentity = parsePreviewIdentity(trackedExact);
  if (!trackedIdentity || trackedIdentity.releaseLine !== preview.id) {
    throw new Error(`Tracked Minecraft preview ${trackedExact} does not identify release line ${preview.id}`);
  }
  const upstreamCandidate = upstream.candidate;
  const comparison = upstreamCandidate ? comparePreview(upstreamCandidate.preview, trackedIdentity) : 0;
  const advancingCandidate = comparison > 0 ? upstreamCandidate : null;
  const stablePromotion = upstream.latestStable?.id === trackedIdentity.releaseLine
    && !repository.minecraft.stableVersions.some(version => version.id === upstream.latestStable.id)
    ? upstream.latestStable
    : null;
  let transition = advancingCandidate ? previewTransition(trackedIdentity, advancingCandidate.preview) : null;
  if (stablePromotion) {
    transition = trackedIdentity.stage === PreviewStage.RELEASE_CANDIDATE
      ? "RELEASE_CANDIDATE_TO_STABLE"
      : trackedIdentity.stage === PreviewStage.PRE_RELEASE
        ? "PRE_RELEASE_TO_STABLE"
        : "SNAPSHOT_TO_STABLE";
  }

  const currentMetadata = metadata.get(trackedExact) ?? null;
  const candidateForCompatibility = stablePromotion ?? advancingCandidate;
  const candidateMetadata = candidateForCompatibility ? metadata.get(candidateForCompatibility.id) ?? null : currentMetadata;
  let components;
  if (candidateForCompatibility) {
    components = adaptersForPreview(repository).map(adapter => classifyLiveComponent(adapter, currentMetadata, candidateMetadata));
  } else {
    components = adaptersForPreview(repository).map(adapter => classifyLiveComponent(adapter, currentMetadata, currentMetadata));
  }
  const aggregate = aggregateCompatibility(components.map(component => component.classification));
  let previewStatus = Status.CURRENT;
  let applyPermitted = false;
  let blockerReason = null;
  if (!candidateForCompatibility && aggregate !== Compatibility.EXACT_COMPATIBLE) {
    previewStatus = Status.ADAPTER_REBASE_REQUIRED;
    blockerReason = `Tracked preview adapter disagrees with authoritative Mojang metadata (${aggregate})`;
  } else if (stablePromotion) {
    previewStatus = Status.STABLE_PROMOTION_REVIEW;
    blockerReason = "Final stable artefacts require the stable promotion compatibility pipeline and are never silently converted from preview support";
  } else if (advancingCandidate) {
    if ([Compatibility.EXACT_COMPATIBLE, Compatibility.METADATA_ONLY_DELTA].includes(aggregate)) {
      previewStatus = Status.PREVIEW_STAGE_ADVANCE;
      applyPermitted = policy.preview.applyCompatibleClassifications.includes(aggregate);
      if (applyPermitted) planMetadataOnlyPreview(repository, advancingCandidate, candidateMetadata, mutationPlan);
    } else if (aggregate === Compatibility.PATCH_CONTEXT_DELTA) {
      previewStatus = Status.PREVIEW_REBASE_AVAILABLE;
      blockerReason = "Mechanical rebase requires exact candidate artefact proof before source mutation";
    } else {
      previewStatus = Status.ADAPTER_REBASE_REQUIRED;
      blockerReason = `Preview candidate cannot be applied while compatibility is ${aggregate}`;
    }
  }
  const candidateDisplay = stablePromotion?.id ?? advancingCandidate?.id ?? trackedExact;
  const candidateStage = stablePromotion ? "STABLE" : advancingCandidate?.preview.stage ?? trackedIdentity.stage;
  const affectedFiles = [
    "manifests/supported-versions.json",
    "manifests/validation-status.json",
    ...adaptersForPreview(repository).flatMap(adapter => [adapter.adapterPath, adapter.patchSetPath, adapter.runtimePath])
  ];
  results.push(componentResult({
    component: "Minecraft preview channel",
    category: "minecraft-preview",
    current: trackedExact,
    latestAllowed: applyPermitted ? candidateDisplay : trackedExact,
    latestUpstream: stablePromotion?.id ?? upstreamCandidate?.id ?? trackedExact,
    lifecycle: trackedIdentity.stage,
    status: previewStatus,
    source: upstream.source,
    observedAt,
    checksum: candidateMetadata?.downloads?.client ? { algorithm: "SHA-1", value: candidateMetadata.downloads.client.sha1 } : null,
    ...impactFor("minecraft", affectedFiles, previewStatus !== Status.CURRENT),
    applyPermitted,
    blockerReason,
    transition,
    compatibility: aggregate
  }));

  for (const other of upstream.otherLines) {
    results.push(componentResult({
      component: `Minecraft preview development line ${other.releaseLine}`,
      category: "minecraft-preview",
      current: null,
      latestAllowed: trackedIdentity.releaseLine,
      latestUpstream: other.id,
      lifecycle: other.preview.stage,
      status: Status.NEW_DEVELOPMENT_LINE,
      source: upstream.source,
      observedAt,
      checksum: null,
      ...impactFor("minecraft", [], false),
      applyPermitted: false,
      reviewReason: `Stage precedence does not compare unrelated release lines; switching from ${trackedIdentity.releaseLine} requires owner review`
    }));
  }

  const selectedReason = comparison < 0
    ? `${upstreamCandidate.id} is lower maturity than tracked ${trackedExact}; the tracked preview remains selected and no downgrade is proposed`
    : comparison === 0 && upstreamCandidate?.id !== trackedExact
      ? `${upstreamCandidate?.id ?? "no candidate"} does not advance tracked ${trackedExact}; no preview regression is proposed`
      : selectionReason(upstreamCandidate, upstream.stages, trackedIdentity.releaseLine);
  return {
    results,
    report: {
      channel: "PREVIEW",
      trackedReleaseLine: trackedIdentity.releaseLine,
      trackedExactPreview: trackedExact,
      trackedStage: trackedIdentity.stage,
      allDiscoveredSameLinePreviewStages: stageInventory(upstream.stages),
      upstreamSameLineCandidate: upstreamCandidate?.id ?? null,
      selectedCandidate: candidateDisplay,
      selectedCandidateStage: candidateStage,
      selectionReason: selectedReason,
      transition,
      stablePromotion: stablePromotion?.id ?? null,
      otherDevelopmentLines: upstream.otherLines.map(other => ({ releaseLine: other.releaseLine, version: other.id, stage: other.preview.stage })),
      clientFrontendCompatibility: compatibilityMap(components)["client-frontend"],
      integratedLogicalServerCompatibility: compatibilityMap(components)["integrated-logical-server"],
      dedicatedLogicalServerCompatibility: compatibilityMap(components)["dedicated-logical-server"],
      aggregate
    }
  };
}

export function analyzeMinecraft(repository, upstream, metadata, policy, observedAt, mutationPlan) {
  const { results, report } = repository.minecraft.trackedPreview
    ? analyzePreview(repository, upstream, metadata, policy, observedAt, mutationPlan)
    : { results: [], report: { channel: "STABLE", trackedExactPreview: null } };

  const stableIds = repository.minecraft.stableVersions.map(version => version.id);
  const latestStable = upstream.latestStable;
  const stableCurrent = repository.minecraft.recommendedStable.id;
  const newStable = latestStable && !stableIds.includes(latestStable.id);
  const stableCompatibility = repository.minecraft.stableVersions.map(version => {
    const officialSourceVersion = version.officialSourceVersion ?? version.id;
    const versionMetadata = metadata.get(officialSourceVersion) ?? null;
    const versionComponents = adaptersForVersion(repository, version.id)
      .map(adapter => classifyLiveComponent(adapter, versionMetadata, versionMetadata));
    return {
      version: version.id,
      officialSourceVersion,
      clientFrontendCompatibility: compatibilityMap(versionComponents)["client-frontend"],
      integratedLogicalServerCompatibility: compatibilityMap(versionComponents)["integrated-logical-server"],
      dedicatedLogicalServerCompatibility: compatibilityMap(versionComponents)["dedicated-logical-server"],
      aggregate: aggregateCompatibility(versionComponents.map(component => component.classification))
    };
  });
  const stableAggregate = aggregateCompatibility(stableCompatibility.map(version => version.aggregate));
  const stableStatus = newStable
    ? Status.STABLE_PROMOTION_REVIEW
    : stableAggregate === Compatibility.EXACT_COMPATIBLE
      ? Status.CURRENT
      : Status.ADAPTER_REBASE_REQUIRED;
  results.push(componentResult({
    component: "Minecraft stable channel",
    category: "minecraft-stable",
    current: stableCurrent,
    latestAllowed: stableIds.at(-1),
    latestUpstream: latestStable?.id ?? null,
    lifecycle: "STABLE",
    status: stableStatus,
    source: upstream.source,
    observedAt,
    checksum: metadata.get(latestStable?.id)?.downloads?.client
      ? { algorithm: "SHA-1", value: metadata.get(latestStable.id).downloads.client.sha1 }
      : null,
    ...impactFor("minecraft", ["manifests/supported-versions.json", "manifests/validation-status.json", "patches/**"], stableStatus !== Status.CURRENT),
    applyPermitted: false,
    blockerReason: newStable
      ? "New stable support requires all three exact component adapters and full compatibility validation; existing stable support is preserved"
      : stableStatus !== Status.CURRENT
        ? `A current stable adapter disagrees with authoritative Mojang metadata (${stableAggregate})`
        : null,
    compatibility: stableAggregate
  }));

  return { results, report: { ...report, stableVersions: stableCompatibility, stableAggregate } };
}

export const minecraftAnalyzerInternals = Object.freeze({ selectionReason, stageInventory });
