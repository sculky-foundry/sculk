const VALIDATION = Object.freeze({
  jdk: [
    "full Gradle validation",
    ":patcher:lowHeapArchiveTest",
    "repository tooling tests",
    "stable runtime structural validation",
    "new exact manual smoke evidence"
  ],
  gradle: [
    "verifyGradleWrapperIntegrity",
    "strict dependency verification",
    "full Gradle validation",
    "deterministic source packaging"
  ],
  node: [
    "Node tooling tests on the pinned workflow line",
    "repository workflow policy",
    "full Gradle validation"
  ],
  dependency: [
    "strict Gradle dependency verification",
    "targeted module tests",
    "full Gradle validation"
  ],
  action: [
    "workflow policy tests",
    "GitHub Actions protected-branch verification"
  ],
  minecraft: [
    "exact candidate artefact verification",
    "client frontend adapter verification",
    "integrated logical server adapter verification",
    "dedicated logical server adapter verification",
    "target parity",
    "new exact manual smoke evidence"
  ]
});

export function impactFor(kind, affectedFiles, changesSource = true) {
  return {
    affectedFiles: [...new Set(affectedFiles)].sort(),
    requiredValidation: [...(VALIDATION[kind] ?? [])],
    canonicalSourceIdentityImpact: changesSource ? "WILL_CHANGE" : "NONE",
    releaseEvidenceImpact: changesSource ? "AUTOMATED_AND_MANUAL_EVIDENCE_INVALIDATED" : "NONE"
  };
}
