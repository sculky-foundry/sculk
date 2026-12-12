import assert from "node:assert/strict";
import test from "node:test";

import { MutationPlan } from "../apply.mjs";
import { analyzeAction, actionsInternals } from "../analyzers/actions.mjs";
import { fetchGitHubActionState, githubInternals } from "../sources/github.mjs";
import { repositoryInternals } from "../repository-state.mjs";

test("GitHub action analyzer advances only to a full immutable commit SHA", () => {
  const oldSha = "1".repeat(40);
  const newSha = "2".repeat(40);
  const occurrences = [
    { action: "example/action", repository: "example/action", reference: oldSha, versionComment: "v6", path: ".github/workflows/ci.yml", line: 1 }
  ];
  const source = {
    source: "https://api.github.com/repos/example/action/releases",
    releases: [
      { sha: oldSha, tag: "v6.0.0", version: "6.0.0", major: 6, publishedAt: null },
      { sha: newSha, tag: "v6.1.0", version: "6.1.0", major: 6, publishedAt: null }
    ],
    allowed: { sha: newSha, tag: "v6.1.0", version: "6.1.0", major: 6, publishedAt: "2026-08-10T00:00:00Z" },
    upstream: { sha: newSha, tag: "v6.1.0", version: "6.1.0", major: 6, publishedAt: "2026-08-10T00:00:00Z" }
  };
  const plan = new MutationPlan("C:\\fixture", [".github/workflows/*.yml"]);
  const result = analyzeAction(occurrences, source, { sameMajor: "apply-allowed" }, "2026-08-23T00:00:00Z", plan);
  assert.equal(result.status, "UPDATE_AVAILABLE");
  assert.equal(result.latestAllowed, `${newSha} (v6.1.0)`);
  assert.equal(plan.operations[0].replacement.includes("@v6"), false);
  assert.equal(plan.operations[0].replacement, `example/action@${newSha} # v6.1.0`);
});

test("GitHub action version comments must identify a stable major", () => {
  assert.equal(actionsInternals.majorFromComment("v6"), 6);
  assert.equal(actionsInternals.majorFromComment("v6.1.0"), 6);
  assert.equal(actionsInternals.majorFromComment(null), null);
});

function packet(payload) {
  const body = Buffer.from(payload, "utf8");
  return Buffer.concat([Buffer.from((body.length + 4).toString(16).padStart(4, "0"), "ascii"), body]);
}

test("GitHub smart references peel an annotated release tag to its exact commit", async () => {
  const commitSha = "b".repeat(40);
  const tagSha = "a".repeat(40);
  const network = {
    async bytes(url) {
      assert.match(url, /example\/action\.git\/info\/refs/);
      return {
        digest: "c".repeat(64),
        bytes: Buffer.concat([
          packet("# service=git-upload-pack\n"),
          Buffer.from("0000", "ascii"),
          packet(`${tagSha} refs/tags/v6.1.0\n`),
          packet(`${commitSha} refs/tags/v6.1.0^{}\n`),
          Buffer.from("0000", "ascii")
        ])
      };
    }
  };
  const result = await fetchGitHubActionState(network, "example/action", 6);
  assert.equal(result.allowed.sha, commitSha);
  assert.equal(result.upstream.sha, commitSha);
  assert.equal(result.releases.length, 1);
});

test("current full SHA remains CURRENT", () => {
  const sha = "d".repeat(40);
  const plan = new MutationPlan("C:\\fixture", [".github/workflows/*.yml"]);
  const result = analyzeAction(
    [{ action: "example/action", repository: "example/action", reference: sha, versionComment: "v6", path: ".github/workflows/ci.yml", line: 1 }],
    {
      source: "https://api.github.com/repos/example/action/releases",
      releases: [{ sha, tag: "v6.1.0", version: "6.1.0", major: 6, publishedAt: null }],
      allowed: { sha, tag: "v6.1.0", version: "6.1.0", major: 6, publishedAt: "2026-08-10T00:00:00Z" },
      upstream: { sha, tag: "v6.1.0", version: "6.1.0", major: 6, publishedAt: "2026-08-10T00:00:00Z" }
    },
    { sameMajor: "apply-allowed" },
    "2026-08-23T00:00:00Z",
    plan
  );
  assert.equal(result.status, "CURRENT");
  assert.deepEqual(plan.operations, []);
});

test("workflow discovery and apply preserve GitHub action subpaths", () => {
  const oldSha = "1".repeat(40);
  const newSha = "2".repeat(40);
  const workflow = repositoryInternals.discoverWorkflow(
    ".github/workflows/ci.yml",
    `steps:\n  - uses: gradle/actions/setup-gradle@${oldSha} # v6\n`
  );
  assert.equal(workflow.actions[0].action, "gradle/actions/setup-gradle");
  assert.equal(workflow.actions[0].repository, "gradle/actions");
  const plan = new MutationPlan("C:\\fixture", [".github/workflows/*.yml"]);
  analyzeAction(
    workflow.actions,
    {
      source: "https://github.com/gradle/actions.git/info/refs",
      releases: [
        { sha: oldSha, tag: "v6.0.0", version: "6.0.0", major: 6 },
        { sha: newSha, tag: "v6.1.0", version: "6.1.0", major: 6 }
      ],
      allowed: { sha: newSha, tag: "v6.1.0", version: "6.1.0", major: 6 },
      upstream: { sha: newSha, tag: "v6.1.0", version: "6.1.0", major: 6 }
    },
    { sameMajor: "apply-allowed" },
    "2026-08-23T00:00:00Z",
    plan
  );
  assert.equal(plan.operations[0].replacement, `gradle/actions/setup-gradle@${newSha} # v6.1.0`);
});

test("unknown or newer action pins are never silently replaced with an older release", () => {
  const olderSha = "1".repeat(40);
  const newerSha = "2".repeat(40);
  const source = {
    source: "https://github.com/example/action.git/info/refs",
    releases: [
      { sha: olderSha, tag: "v6.1.0", version: "6.1.0", major: 6 },
      { sha: newerSha, tag: "v6.2.0", version: "6.2.0", major: 6 }
    ],
    allowed: { sha: olderSha, tag: "v6.1.0", version: "6.1.0", major: 6 },
    upstream: { sha: olderSha, tag: "v6.1.0", version: "6.1.0", major: 6 }
  };
  const plan = new MutationPlan("C:\\fixture", [".github/workflows/*.yml"]);
  const result = analyzeAction(
    [{ action: "example/action", repository: "example/action", reference: newerSha, versionComment: "v6.2.0", path: ".github/workflows/ci.yml", line: 1 }],
    source,
    { sameMajor: "apply-allowed" },
    "2026-08-23T00:00:00Z",
    plan
  );
  assert.equal(result.status, "POLICY_VIOLATION");
  assert.deepEqual(plan.operations, []);
});

test("conflicting normalised GitHub action versions are rejected", () => {
  const refs = new Map([
    ["v6.1", "1".repeat(40)],
    ["v6.1.0", "2".repeat(40)]
  ]);
  assert.throws(
    () => githubInternals.actionReleasesFromRefs(refs, "example/action"),
    error => error.kind === "UPSTREAM_AMBIGUITY"
  );
});

test("equivalent GitHub tag aliases resolve deterministically when their commit agrees", () => {
  const sha = "1".repeat(40);
  const releases = githubInternals.actionReleasesFromRefs(new Map([
    ["v6.1", sha],
    ["v6.1.0", sha]
  ]), "example/action");
  assert.deepEqual(releases.map(release => release.tag), ["v6.1.0"]);
});

test("irrelevant historical tag conflicts cannot block the selected or latest major", () => {
  const releases = githubInternals.actionReleasesFromRefs(new Map([
    ["v1.0", "1".repeat(40)],
    ["v1.0.0", "2".repeat(40)],
    ["v6.1.0", "3".repeat(40)]
  ]), "example/action", 6);
  assert.equal(releases.at(-1).tag, "v6.1.0");
});
