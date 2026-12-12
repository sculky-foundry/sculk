import assert from "node:assert/strict";
import test from "node:test";

import {
  CODEX_BRANCH_PATTERN,
  WorkflowPolicyError,
  assertPublicBranchRuleset,
  assertPrePublicationBranch,
  assertPublicBranch,
  assertPublicPromotion,
  assertVersionTag,
  verifyCiEnvironment,
  verifyPublicControlPlane
} from "../../scripts/git-workflow.mjs";

function rejectsPolicy(operation) {
  assert.throws(operation, failure => {
    assert.ok(failure instanceof WorkflowPolicyError);
    assert.equal(failure.code, "SCULK_GIT_POLICY");
    return true;
  });
}

test("pre-publication local main-only development is valid", () => {
  assert.equal(assertPrePublicationBranch("main"), "main");
  rejectsPolicy(() => assertPrePublicationBranch("develop"));
  rejectsPolicy(() => assertPrePublicationBranch("codex/preserve-runtime-retention"));
});

test("public Codex branches describe a bounded change", () => {
  assert.match("codex/preserve-runtime-retention", CODEX_BRANCH_PATTERN);
  assert.equal(assertPublicBranch("codex/preserve-runtime-retention"), "codex/preserve-runtime-retention");
  assert.equal(assertPublicBranch("develop"), "develop");
  assert.equal(assertPublicBranch("main"), "main");

  for (const branch of [
    "codex/20260820-001",
    "codex/2026-08-20-001",
    "codex/feature",
    "codex/" + "a".repeat(64) + "-change",
    "codex/20260820-1",
    "codex/20260820-0001",
    "codex/2026082-001",
    "Codex/20260820-001",
    "work/2026-08-20-release",
    "release/1.0.0"
  ]) {
    rejectsPolicy(() => assertPublicBranch(branch));
  }
});

test("public promotion is codex to develop and develop to main only", () => {
  assert.deepEqual(assertPublicPromotion("codex/preserve-runtime-retention", "develop"), {
    source: "codex/preserve-runtime-retention",
    target: "develop"
  });
  assert.deepEqual(assertPublicPromotion("develop", "main"), {
    source: "develop",
    target: "main"
  });
  rejectsPolicy(() => assertPublicPromotion("codex/preserve-runtime-retention", "main"));
  rejectsPolicy(() => assertPublicPromotion("main", "develop"));
  rejectsPolicy(() => assertPublicPromotion("develop", "codex/preserve-runtime-retention"));
});

test("public develop and main reject direct-push-capable rulesets", () => {
  const protectedRuleset = {
    target: "branch",
    enforcement: "active",
    bypass_actors: [],
    conditions: {
      ref_name: {
        include: ["refs/heads/develop", "refs/heads/main"],
        exclude: []
      }
    },
    rules: [
      { type: "deletion" },
      { type: "non_fast_forward" },
      {
        type: "pull_request",
        parameters: {
          dismiss_stale_reviews_on_push: true,
          require_code_owner_review: false,
          require_last_push_approval: true,
          required_approving_review_count: 1,
          required_review_thread_resolution: true
        }
      },
      {
        type: "required_status_checks",
        parameters: {
          strict_required_status_checks_policy: true,
          do_not_enforce_on_create: false,
          required_status_checks: [{ context: "Required verification" }]
        }
      }
    ]
  };
  assert.equal(assertPublicBranchRuleset(protectedRuleset), protectedRuleset);
  rejectsPolicy(() => assertPublicBranchRuleset({
    ...protectedRuleset,
    rules: protectedRuleset.rules.filter(rule => rule.type !== "pull_request")
  }));
  rejectsPolicy(() => assertPublicBranchRuleset({
    ...protectedRuleset,
    bypass_actors: [{ actor_id: 1, actor_type: "RepositoryRole", bypass_mode: "always" }]
  }));
});

test("CI validates public pull request promotion directions", () => {
  assert.doesNotThrow(() => verifyCiEnvironment({
    GITHUB_EVENT_NAME: "pull_request",
    GITHUB_HEAD_REF: "codex/preserve-runtime-retention",
    GITHUB_BASE_REF: "develop"
  }));
  assert.doesNotThrow(() => verifyCiEnvironment({
    GITHUB_EVENT_NAME: "pull_request",
    GITHUB_HEAD_REF: "develop",
    GITHUB_BASE_REF: "main"
  }));
  rejectsPolicy(() => verifyCiEnvironment({
    GITHUB_EVENT_NAME: "pull_request",
    GITHUB_HEAD_REF: "codex/preserve-runtime-retention",
    GITHUB_BASE_REF: "main"
  }));
});

test("version tags are exact unprefixed X.Y.Z", () => {
  assert.equal(assertVersionTag("1.0.0"), "1.0.0");
  for (const tag of ["v1.0.0", "1.0", "1.0.0-rc.1", "release/1.0.0"]) {
    rejectsPolicy(() => assertVersionTag(tag));
  }
});

test("tracked public control plane validates without requiring local develop", async () => {
  await assert.doesNotReject(verifyPublicControlPlane());
});
