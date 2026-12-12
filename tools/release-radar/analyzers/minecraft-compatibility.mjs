export const Compatibility = Object.freeze({
  EXACT_COMPATIBLE: "EXACT_COMPATIBLE",
  METADATA_ONLY_DELTA: "METADATA_ONLY_DELTA",
  PATCH_CONTEXT_DELTA: "PATCH_CONTEXT_DELTA",
  ABI_DELTA: "ABI_DELTA",
  RESOURCE_DELTA: "RESOURCE_DELTA",
  JAVA_RUNTIME_DELTA: "JAVA_RUNTIME_DELTA",
  SEMANTIC_REVIEW_REQUIRED: "SEMANTIC_REVIEW_REQUIRED",
  UNSUPPORTED: "UNSUPPORTED"
});

function stableJson(value) {
  if (Array.isArray(value)) return `[${value.map(stableJson).join(",")}]`;
  if (value && typeof value === "object") {
    return `{${Object.keys(value).sort().map(key => `${JSON.stringify(key)}:${stableJson(value[key])}`).join(",")}}`;
  }
  return JSON.stringify(value);
}

function entries(value) {
  if (value instanceof Map) return [...value.entries()];
  return Object.entries(value ?? {});
}

export function classifyCompatibility(current, candidate) {
  if (!candidate || candidate.unsupported) return Compatibility.UNSUPPORTED;
  if (current.javaMajor !== candidate.javaMajor) return Compatibility.JAVA_RUNTIME_DELTA;
  if (current.artifact?.sha1 === candidate.artifact?.sha1 && current.artifact?.size === candidate.artifact?.size) {
    return Compatibility.EXACT_COMPATIBLE;
  }
  if (!current.surfaceKnown || !candidate.surfaceKnown) return Compatibility.SEMANTIC_REVIEW_REQUIRED;

  const currentClasses = new Map(entries(current.classes));
  const candidateClasses = new Map(entries(candidate.classes));
  for (const [name, currentClass] of currentClasses) {
    const candidateClass = candidateClasses.get(name);
    if (!candidateClass) return Compatibility.ABI_DELTA;
    if (stableJson(currentClass.members ?? []) !== stableJson(candidateClass.members ?? [])) return Compatibility.ABI_DELTA;
  }
  const currentResources = new Map(entries(current.resources));
  const candidateResources = new Map(entries(candidate.resources));
  for (const [path, digest] of currentResources) {
    if (!candidateResources.has(path) || candidateResources.get(path) !== digest) return Compatibility.RESOURCE_DELTA;
  }
  const allClassBytesEqual = [...currentClasses].every(([name, value]) => candidateClasses.get(name)?.sha256 === value.sha256);
  if (allClassBytesEqual) return Compatibility.METADATA_ONLY_DELTA;
  const patchContextsEqual = [...currentClasses].every(([name, value]) =>
    value.patchContextHash === undefined || candidateClasses.get(name)?.patchContextHash === value.patchContextHash
  );
  return patchContextsEqual ? Compatibility.METADATA_ONLY_DELTA : Compatibility.PATCH_CONTEXT_DELTA;
}

const SEVERITY = Object.freeze({
  [Compatibility.EXACT_COMPATIBLE]: 0,
  [Compatibility.METADATA_ONLY_DELTA]: 1,
  [Compatibility.PATCH_CONTEXT_DELTA]: 2,
  [Compatibility.RESOURCE_DELTA]: 3,
  [Compatibility.ABI_DELTA]: 4,
  [Compatibility.JAVA_RUNTIME_DELTA]: 5,
  [Compatibility.SEMANTIC_REVIEW_REQUIRED]: 6,
  [Compatibility.UNSUPPORTED]: 7
});

export function aggregateCompatibility(classifications) {
  if (!Array.isArray(classifications) || classifications.length === 0) return Compatibility.UNSUPPORTED;
  return [...classifications].sort((left, right) => SEVERITY[left] - SEVERITY[right]).at(-1);
}

export function classifyLiveComponent(adapter, currentMetadata, candidateMetadata) {
  const side = adapter.side;
  const expected = {
    sha1: adapter.patchSet.expectedOfficialJarSha1,
    size: adapter.patchSet.expectedOfficialJarSize
  };
  const observedCurrent = currentMetadata?.downloads?.[side];
  if (!observedCurrent || observedCurrent.sha1 !== expected.sha1 || observedCurrent.size !== expected.size) {
    return {
      component: adapter.component,
      target: adapter.target,
      side,
      classification: Compatibility.UNSUPPORTED,
      reason: "Tracked adapter artefact identity disagrees with current authoritative Mojang metadata",
      touchSurface: adapter.touchSurface
    };
  }
  const candidateArtifact = candidateMetadata?.downloads?.[side];
  if (!candidateMetadata || !candidateArtifact) {
    return {
      component: adapter.component,
      target: adapter.target,
      side,
      classification: Compatibility.UNSUPPORTED,
      reason: "Candidate artefact metadata is unavailable",
      touchSurface: adapter.touchSurface,
      rebasePlan: null
    };
  }
  const classification = classifyCompatibility(
    { artifact: expected, javaMajor: currentMetadata.javaMajor, surfaceKnown: false },
    { artifact: candidateArtifact, javaMajor: candidateMetadata?.javaMajor, surfaceKnown: false }
  );
  const reasons = {
    [Compatibility.EXACT_COMPATIBLE]: "Candidate reuses the exact verified official artefact",
    [Compatibility.METADATA_ONLY_DELTA]: "Candidate identity changed while the exact official artefact remained identical",
    [Compatibility.JAVA_RUNTIME_DELTA]: `Minecraft Java runtime changed from ${currentMetadata.javaMajor} to ${candidateMetadata?.javaMajor}`,
    [Compatibility.SEMANTIC_REVIEW_REQUIRED]: "Official artefact identity changed; touched classes, members, patch contexts, and resources require exact artefact inspection",
    [Compatibility.UNSUPPORTED]: "Candidate artefact metadata is unavailable"
  };
  return {
    component: adapter.component,
    target: adapter.target,
    side,
    classification,
    reason: reasons[classification] ?? "Candidate requires compatibility analysis",
    touchSurface: adapter.touchSurface,
    rebasePlan: classification === Compatibility.SEMANTIC_REVIEW_REQUIRED
      ? {
          classes: adapter.touchSurface.classes.map(item => item.className),
          methods: adapter.touchSurface.classes.flatMap(item => item.members.map(member => ({ className: item.className, ...member }))),
          resources: adapter.touchSurface.resources,
          requiredChecks: [
            "lease candidate artefact through the central workspace artefact lifecycle",
            "verify Mojang SHA-1 and size before inspection",
            "compare exact touched class bytes and declared members",
            "verify exact patch contexts and instruction offsets",
            "verify touched resources and shader identifiers",
            "compile overlay ABI and run target parity"
          ]
        }
      : null
  };
}

export const compatibilityInternals = Object.freeze({ stableJson, SEVERITY });
