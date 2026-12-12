export const Status = Object.freeze({
  CURRENT: "CURRENT",
  UPDATE_AVAILABLE: "UPDATE_AVAILABLE",
  SECURITY_UPDATE: "SECURITY_UPDATE",
  EOL: "EOL",
  EOL_APPROACHING: "EOL_APPROACHING",
  POLICY_VIOLATION: "POLICY_VIOLATION",
  MAJOR_POLICY_REVIEW: "MAJOR_POLICY_REVIEW",
  RUNTIME_COMPATIBILITY_REVIEW: "RUNTIME_COMPATIBILITY_REVIEW",
  ADAPTER_REBASE_REQUIRED: "ADAPTER_REBASE_REQUIRED",
  PREVIEW_REBASE_AVAILABLE: "PREVIEW_REBASE_AVAILABLE",
  PREVIEW_STAGE_ADVANCE: "PREVIEW_STAGE_ADVANCE",
  NEW_DEVELOPMENT_LINE: "NEW_DEVELOPMENT_LINE",
  STABLE_PROMOTION_REVIEW: "STABLE_PROMOTION_REVIEW",
  UPSTREAM_UNAVAILABLE: "UPSTREAM_UNAVAILABLE",
  UPSTREAM_INVALID: "UPSTREAM_INVALID",
  UNVERIFIED: "UNVERIFIED",
  APPLY_BLOCKED: "APPLY_BLOCKED"
});

const STATUS_VALUES = new Set(Object.values(Status));

export function componentResult(fields) {
  const required = [
    "component",
    "category",
    "current",
    "latestAllowed",
    "latestUpstream",
    "lifecycle",
    "status",
    "source",
    "observedAt",
    "affectedFiles",
    "requiredValidation",
    "canonicalSourceIdentityImpact",
    "releaseEvidenceImpact",
    "applyPermitted"
  ];
  for (const name of required) {
    if (!(name in fields)) {
      throw new Error(`Release Radar result is missing ${name}`);
    }
  }
  if (!STATUS_VALUES.has(fields.status)) {
    throw new Error(`Unknown Release Radar status: ${fields.status}`);
  }
  return Object.freeze({
    checksum: null,
    blockerReason: null,
    reviewReason: null,
    ...fields,
    affectedFiles: [...fields.affectedFiles].sort(),
    requiredValidation: [...fields.requiredValidation]
  });
}

export function unavailableResult({ component, category, source, observedAt, error, affectedFiles = [] }) {
  const invalidKinds = new Set(["SCHEMA_FAILURE", "INTEGRITY_FAILURE", "UPSTREAM_AMBIGUITY"]);
  return componentResult({
    component,
    category,
    current: null,
    latestAllowed: null,
    latestUpstream: null,
    lifecycle: "UNKNOWN",
    status: invalidKinds.has(error?.kind) ? Status.UPSTREAM_INVALID : Status.UPSTREAM_UNAVAILABLE,
    source,
    observedAt,
    affectedFiles,
    requiredValidation: [],
    canonicalSourceIdentityImpact: "NONE",
    releaseEvidenceImpact: "NONE",
    applyPermitted: false,
    blockerReason: `${error?.kind ?? "NETWORK_UNAVAILABLE"}: ${error?.message ?? "upstream unavailable"}`
  });
}

export function summarize(results) {
  const summary = {
    current: 0,
    updates: 0,
    securityUpdates: 0,
    eol: 0,
    eolApproaching: 0,
    policyReviews: 0,
    minecraftPreviewAdvances: 0,
    minecraftRebases: 0,
    unavailableUpstreams: 0,
    applyBlocked: 0
  };
  for (const result of results) {
    let policyReviewCounted = false;
    switch (result.status) {
      case Status.CURRENT: summary.current += 1; break;
      case Status.UPDATE_AVAILABLE: summary.updates += 1; break;
      case Status.SECURITY_UPDATE: summary.securityUpdates += 1; break;
      case Status.EOL: summary.eol += 1; break;
      case Status.EOL_APPROACHING: summary.eolApproaching += 1; break;
      case Status.MAJOR_POLICY_REVIEW:
      case Status.POLICY_VIOLATION:
      case Status.RUNTIME_COMPATIBILITY_REVIEW:
      case Status.STABLE_PROMOTION_REVIEW:
        summary.policyReviews += 1;
        policyReviewCounted = true;
        break;
      case Status.PREVIEW_STAGE_ADVANCE: summary.minecraftPreviewAdvances += 1; break;
      case Status.ADAPTER_REBASE_REQUIRED:
      case Status.PREVIEW_REBASE_AVAILABLE:
        summary.minecraftRebases += 1;
        break;
      case Status.UPSTREAM_UNAVAILABLE:
      case Status.UPSTREAM_INVALID:
        summary.unavailableUpstreams += 1;
        break;
      case Status.APPLY_BLOCKED: summary.applyBlocked += 1; break;
      default: break;
    }
    if (result.reviewReason && !policyReviewCounted) {
      summary.policyReviews += 1;
    }
    if (!result.applyPermitted && result.blockerReason && result.status !== Status.APPLY_BLOCKED) {
      summary.applyBlocked += 1;
    }
  }
  return summary;
}

export function sortResults(results) {
  return [...results].sort((left, right) =>
    left.category.localeCompare(right.category, "en") || left.component.localeCompare(right.component, "en")
  );
}
