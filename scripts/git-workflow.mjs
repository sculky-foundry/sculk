import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";
import { readFile, readdir } from "node:fs/promises";
import path from "node:path";
import { fileURLToPath } from "node:url";

export const PUBLICATION_POLICY = Object.freeze(JSON.parse(readFileSync(
  new URL("../manifests/publication-policy.json", import.meta.url), "utf8"
)));
const PRIVATE_FILE_NAME_PATTERNS = PUBLICATION_POLICY.privateFileNamePatterns.map(pattern => new RegExp(pattern, "iu"));
const PRIVATE_FILE_NAMES = new Set(PUBLICATION_POLICY.privateFileNames.map(name => name.toLowerCase()));
export const CODEX_BRANCH_PATTERN = new RegExp(PUBLICATION_POLICY.workBranchPattern, "u");
export const VERSION_TAG_PATTERN = /^[0-9]+\.[0-9]+\.[0-9]+$/u;
export const PUBLIC_PERMANENT_BRANCHES = Object.freeze([...PUBLICATION_POLICY.permanentBranches]);

const REPOSITORY_ROOT = fileURLToPath(new URL("..", import.meta.url));
const REQUIRED_STATUS = "Required verification";
const REQUIRED_PULL_REQUEST_POLICY = Object.freeze({
  dismiss_stale_reviews_on_push: true,
  require_code_owner_review: false,
  require_last_push_approval: true,
  required_approving_review_count: 1,
  required_review_thread_resolution: true
});

export class WorkflowPolicyError extends Error {
  constructor(message) {
    super(message);
    this.name = "WorkflowPolicyError";
    this.code = "SCULK_GIT_POLICY";
  }
}

function requirePolicy(condition, message) {
  if (!condition) {
    throw new WorkflowPolicyError(message);
  }
}

export function assertPrePublicationBranch(branch) {
  requirePolicy(
    branch === "main",
    `Pre-publication development permits the existing local main branch; received ${branch}.`
  );
  return branch;
}

export function assertPublicBranch(branch) {
  requirePolicy(
    PUBLIC_PERMANENT_BRANCHES.includes(branch) || validWorkBranch(branch),
    `Invalid public Sculk branch: ${branch}.`
  );
  return branch;
}

export function assertPublicPromotion(source, target) {
  const codexToDevelop = validWorkBranch(source) && target === "develop";
  const developToMain = source === "develop" && target === "main";
  requirePolicy(
    codexToDevelop || developToMain,
    `Invalid public Sculk promotion: ${source} -> ${target}.`
  );
  return { source, target };
}

function validWorkBranch(branch) {
  return branch.length <= PUBLICATION_POLICY.maximumWorkBranchLength
    && CODEX_BRANCH_PATTERN.test(branch);
}

export function assertCommitMessage(message) {
  const lines = message.replaceAll("\r\n", "\n").replace(/\n+$/u, "").split("\n");
  const subject = lines[0];
  const scoped = /^([a-z]+)\(([a-z]+)\)(!)?: ([a-z][\x20-\x7e]+)$/u.exec(subject);
  if (scoped) {
    requirePolicy(PUBLICATION_POLICY.commitTypes.includes(scoped[1])
      && PUBLICATION_POLICY.commitScopes.includes(scoped[2]),
    "Use a recognised commit type and scope; see docs/development/CHANGE-CONVENTIONS.md.");
  } else {
    requirePolicy(/^[A-Z][a-z]+(?:-[a-z]+)* [\x21-\x7e][\x20-\x7e]*$/u.test(subject),
      "Start the commit title with a capitalised imperative verb followed by the change.");
  }
  const summary = scoped?.[4] ?? subject;
  requirePolicy(subject.length <= PUBLICATION_POLICY.maximumSubjectLength
    && !/[.\s]$/u.test(subject) && summary.split(/\s+/u).length >= 2,
  "Commit subject must be concise (at most 72 characters), specific, and have no trailing period.");
  requirePolicy(!/^(?:wip|update files|fix bugs|make changes|misc changes)$/iu.test(summary),
    "Describe the observable change instead of a placeholder summary.");
  requirePolicy(lines.length === 1 || lines[1] === "", "Separate the commit body with a blank line.");
  requirePolicy(!scoped?.[3] || lines.some(line => /^BREAKING CHANGE: \S/u.test(line)),
    "A breaking subject requires a BREAKING CHANGE explanation in the body.");
  return subject;
}

export function assertPublishablePath(name) {
  requirePolicy(typeof name === "string" && name.length > 0
    && !/[\\\x00-\x1f:]/u.test(name) && !name.startsWith("/"), "Unsafe publication path.");
  const parts = name.split("/");
  requirePolicy(parts.every(part => part && part !== "." && part !== ".."), "Unsafe publication path.");
  requirePolicy(parts.length === 1 || !PUBLICATION_POLICY.privateRootDirectoryNames.includes(parts[0].toLowerCase()),
    `Local root directory cannot be published: ${name}`);
  requirePolicy(parts.slice(0, -1).every((part, index) =>
    (!part.startsWith(".") || (index === 0 && PUBLICATION_POLICY.publicDotDirectories.includes(part)))
      && !PUBLICATION_POLICY.privateDirectoryNames.includes(part.toLowerCase())), `Local directory cannot be published: ${name}`);
  requirePolicy(!PRIVATE_FILE_NAMES.has(parts.at(-1).toLowerCase())
    && !PRIVATE_FILE_NAME_PATTERNS.some(pattern => pattern.test(parts.at(-1)))
    && (!/\.jar$/iu.test(name) || name === PUBLICATION_POLICY.approvedJar)
    && !/^patches\/client\/[^/]+\/(?:menu-theme\/|resource-pack\/|font\/MinecraftFive-(?:Regular|Bold)\.ttf$)/iu.test(name),
  `Private or generated file cannot be published: ${name}`);
  return name;
}

function localGit(root, args) {
  return execFileSync("git", ["-c", `safe.directory=${path.resolve(root).replaceAll("\\", "/")}`,
    "--no-optional-locks", ...args], { cwd: root, encoding: "utf8", maxBuffer: 32 * 1024 * 1024 });
}

export function verifyIndexPublicationBoundary(root = REPOSITORY_ROOT) {
  const entries = localGit(root, ["ls-files", "--stage", "-z"]).split("\0").filter(Boolean);
  for (const entry of entries) {
    const tab = entry.indexOf("\t");
    const [mode, , stage] = entry.slice(0, tab).split(" ");
    requirePolicy(["100644", "100755"].includes(mode) && stage === "0",
      "Publication requires resolved regular files, without symlinks or submodules.");
    assertPublishablePath(entry.slice(tab + 1));
  }
  return entries.length;
}

export function verifyPublicationHistory(root = REPOSITORY_ROOT, base) {
  const head = localGit(root, ["rev-parse", "--verify", "HEAD"]).trim();
  requirePolicy(base === undefined || /^(?:[0-9a-f]{40}|[0-9a-f]{64})$/u.test(base), "Base must be a full local commit ID.");
  if (base) localGit(root, ["merge-base", "--is-ancestor", base, head]);
  requirePolicy(localGit(root, ["rev-parse", "--is-shallow-repository"]).trim() === "false",
    "History publication review requires a complete local history.");
  const commits = localGit(root, ["rev-list", base ? `${base}..${head}` : head]).trim().split("\n").filter(Boolean);
  for (const commit of commits) {
    for (const entry of localGit(root, ["ls-tree", "-rz", commit]).split("\0").filter(Boolean)) {
      const tab = entry.indexOf("\t");
      requirePolicy(/^(?:100644|100755) blob /u.test(entry.slice(0, tab)), "History contains a non-regular publication entry.");
      assertPublishablePath(entry.slice(tab + 1));
    }
  }
  return { head, reviewedCommits: commits.length };
}

export function assertVersionTag(tag) {
  requirePolicy(VERSION_TAG_PATTERN.test(tag), `Invalid Sculk version tag: ${tag}.`);
  return tag;
}

function requiredChecks(ruleset) {
  return ruleset.rules.find(rule => rule.type === "required_status_checks")?.parameters;
}

export function assertPublicBranchRuleset(ruleset) {
  requirePolicy(ruleset.target === "branch", "Public branch ruleset must target branches.");
  requirePolicy(ruleset.enforcement === "active", "Public branch ruleset must be active.");
  requirePolicy(
    Array.isArray(ruleset.bypass_actors) && ruleset.bypass_actors.length === 0,
    "Public develop/main must not have a normal direct-push bypass."
  );
  requirePolicy(
    JSON.stringify(ruleset.conditions?.ref_name?.include) === JSON.stringify([
      "refs/heads/develop",
      "refs/heads/main"
    ]),
    "Public branch ruleset must protect exactly develop and main."
  );
  requirePolicy(
    ["deletion", "non_fast_forward", "pull_request", "required_status_checks"].every(
      type => ruleset.rules.some(rule => rule.type === type)
    ),
    "Public branch ruleset is missing a required protection."
  );
  const pullRequests = ruleset.rules.find(rule => rule.type === "pull_request")?.parameters;
  requirePolicy(
    JSON.stringify(pullRequests) === JSON.stringify(REQUIRED_PULL_REQUEST_POLICY),
    "Public develop/main changes must use the reviewed pull-request policy."
  );
  const checks = requiredChecks(ruleset);
  requirePolicy(checks?.strict_required_status_checks_policy === true, "Required checks must be strict.");
  requirePolicy(
    JSON.stringify(checks?.required_status_checks) === JSON.stringify([{ context: REQUIRED_STATUS }]),
    `Public branches must require ${REQUIRED_STATUS}.`
  );
  return ruleset;
}

export function parseWorkflowActionReferences(workflow) {
  return workflow.split(/\r?\n/u).flatMap((line, index) => {
    const match = /^\s*uses:\s*["']?([^"'#\s]+)["']?(?:\s+#.*)?$/u.exec(line);
    return match ? [{ line: index + 1, reference: match[1] }] : [];
  });
}

export async function verifyPinnedWorkflowActions(root = REPOSITORY_ROOT) {
  const workflowRoot = path.join(root, ".github", "workflows");
  const files = (await readdir(workflowRoot))
    .filter(name => /\.ya?ml$/u.test(name))
    .sort((left, right) => left.localeCompare(right, "en"));
  requirePolicy(files.length > 0, "No tracked GitHub Actions workflows were found.");
  for (const file of files) {
    const workflow = await readFile(path.join(workflowRoot, file), "utf8");
    for (const action of parseWorkflowActionReferences(workflow)) {
      if (action.reference.startsWith("./")) {
        continue;
      }
      requirePolicy(
        /^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+(?:\/[A-Za-z0-9_.-]+)*@[0-9a-f]{40}$/u
          .test(action.reference),
        `External action must use a full commit SHA: ${file}:${action.line} ${action.reference}`
      );
    }
  }
}

export async function verifyPublicControlPlane(root = REPOSITORY_ROOT) {
  const ruleset = JSON.parse(await readFile(
    path.join(root, ".github", "rulesets", "develop-main.json"),
    "utf8"
  ));
  assertPublicBranchRuleset(ruleset);
  await verifyPinnedWorkflowActions(root);

  const tags = JSON.parse(await readFile(
    path.join(root, ".github", "rulesets", "release.json"),
    "utf8"
  ));
  requirePolicy(tags.target === "tag", "Release protection must target tags.");
  requirePolicy(
    JSON.stringify(tags.conditions.ref_name.include) === JSON.stringify(["refs/tags/*"]),
    "Release protection must cover version tags."
  );
  requirePolicy(
    ["deletion", "update"].every(type => tags.rules.some(rule => rule.type === type)),
    "Release tags must reject deletion and updates."
  );

  const release = await readFile(path.join(root, ".github", "workflows", "release.yml"), "utf8");
  requirePolicy(
    release.includes("MAIN_COMMIT=\"$(git rev-parse refs/remotes/origin/main)\"")
      && release.includes("test \"$TAG_COMMIT\" = \"$MAIN_COMMIT\""),
    "Release tags must resolve to the canonical main source revision."
  );
  requirePolicy(
    !release.includes("refs/heads/release/"),
    "Release branches are not part of the MVP workflow."
  );
}

export function verifyCiEnvironment(environment = process.env) {
  const event = environment.GITHUB_EVENT_NAME;
  if (event === "pull_request" || event === "pull_request_target") {
    requirePolicy(environment.GITHUB_HEAD_REF, "Pull request source branch is missing.");
    requirePolicy(environment.GITHUB_BASE_REF, "Pull request target branch is missing.");
    assertPublicPromotion(environment.GITHUB_HEAD_REF, environment.GITHUB_BASE_REF);
    return;
  }

  const refType = environment.GITHUB_REF_TYPE;
  const refName = environment.GITHUB_REF_NAME;
  if (refType === "tag" || environment.GITHUB_REF?.startsWith("refs/tags/")) {
    assertVersionTag(refName ?? environment.GITHUB_REF.slice("refs/tags/".length));
    return;
  }
  if (refName) {
    assertPublicBranch(refName);
  }
}

function currentBranch(root = REPOSITORY_ROOT) {
  return localGit(root, ["branch", "--show-current"]).trim();
}

export async function main(args = process.argv.slice(2)) {
  const command = args.shift();
  if (command === "ci-verify") {
    await verifyPublicControlPlane();
    verifyIndexPublicationBoundary();
    verifyCiEnvironment();
    return;
  }
  if (command === "verify-pre-publication") {
    assertPrePublicationBranch(currentBranch());
    return;
  }
  if (command === "validate-branch" && args.length === 1) {
    assertPublicBranch(args[0]);
    return;
  }
  if (command === "validate-promotion" && args.length === 2) {
    assertPublicPromotion(args[0], args[1]);
    return;
  }
  if (command === "validate-message" && args.length === 1) {
    assertCommitMessage(await readFile(args[0], "utf8"));
    return;
  }
  if (command === "verify-index" && args.length === 0) {
    verifyIndexPublicationBoundary();
    return;
  }
  if (command === "verify-history" && args.length <= 1) {
    process.stdout.write(`${JSON.stringify(verifyPublicationHistory(REPOSITORY_ROOT, args[0]))}\n`);
    return;
  }
  throw new WorkflowPolicyError(
    "Usage: git-workflow.mjs <ci-verify|verify-pre-publication|validate-branch <branch>|validate-promotion <source> <target>|validate-message <file>|verify-index|verify-history [base-commit]>"
  );
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main().catch(failure => {
    const code = failure?.code === "SCULK_GIT_POLICY" ? failure.code : "SCULK_GIT_POLICY_INTERNAL";
    process.stderr.write(`${code}: ${failure instanceof Error ? failure.message : String(failure)}\n`);
    process.exitCode = 1;
  });
}
