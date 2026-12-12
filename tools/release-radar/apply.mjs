import { lstat, open, readFile, rename, unlink } from "node:fs/promises";
import { dirname, isAbsolute, join, relative, resolve, sep } from "node:path";
import { createHash, randomUUID } from "node:crypto";

function invariantPath(value) {
  return value.split(sep).join("/");
}

function matchSegment(pattern, value) {
  const expression = "^" + pattern
    .replace(/[.+^${}()|[\]\\]/g, "\\$&")
    .replaceAll("**", "\u0000")
    .replaceAll("*", "[^/]*")
    .replaceAll("\u0000", ".*") + "$";
  return new RegExp(expression).test(value);
}

function requireAllowed(path, allowedPatterns) {
  if (!allowedPatterns.some(pattern => matchSegment(pattern, path))) {
    throw new Error(`Release Radar apply refuses non-allowlisted file: ${path}`);
  }
}

function requireInside(workspace, path) {
  const absolute = resolve(workspace, path);
  const rel = relative(workspace, absolute);
  if (rel.startsWith(".." + sep) || rel === ".." || isAbsolute(rel)) {
    throw new Error(`Release Radar apply path escapes the workspace: ${path}`);
  }
  return absolute;
}

async function requireUnlinkedPath(workspace, path) {
  const absolute = requireInside(workspace, path);
  const rel = relative(workspace, absolute);
  let current = workspace;
  if ((await lstat(current)).isSymbolicLink()) {
    throw new Error(`Release Radar apply refuses linked workspace: ${workspace}`);
  }
  for (const segment of rel.split(sep)) {
    current = resolve(current, segment);
    const attributes = await lstat(current);
    if (attributes.isSymbolicLink()) {
      throw new Error(`Release Radar apply refuses linked path: ${path}`);
    }
  }
  return absolute;
}

export class MutationPlan {
  constructor(workspace, allowedPatterns) {
    this.workspace = workspace;
    this.allowedPatterns = allowedPatterns;
    this.operations = [];
  }

  replace(path, expected, replacement, reason, expectedCount = 1) {
    requireAllowed(path, this.allowedPatterns);
    if (typeof expected !== "string" || expected.length === 0 || typeof replacement !== "string") {
      throw new Error(`Invalid text mutation for ${path}`);
    }
    if (expected === replacement) return;
    this.operations.push({ kind: "text-replace", path: invariantPath(path), expected, replacement, expectedCount, reason });
  }

  writeBytes(path, bytes, expectedSha256, reason) {
    requireAllowed(path, this.allowedPatterns);
    this.operations.push({ kind: "binary-write", path: invariantPath(path), bytes, expectedSha256, reason });
  }

  get changedFiles() {
    return [...new Set(this.operations.map(operation => operation.path))].sort();
  }
}

function countOccurrences(text, needle) {
  let count = 0;
  let offset = 0;
  while (true) {
    const index = text.indexOf(needle, offset);
    if (index < 0) return count;
    count += 1;
    offset = index + needle.length;
  }
}

async function replaceFile(workspace, path, expected, replacement, writeStaged) {
  const target = await requireUnlinkedPath(workspace, path);
  const attributes = await lstat(target);
  if (!attributes.isFile() || attributes.nlink !== 1) {
    throw new Error(`Release Radar apply requires an unlinked regular file: ${path}`);
  }
  const parent = dirname(target);
  const parentIdentity = await lstat(parent);
  async function requireStagingParent() {
    await requireUnlinkedPath(workspace, parent);
    const current = await lstat(parent);
    if (current.dev !== parentIdentity.dev || current.ino !== parentIdentity.ino) {
      throw new Error(`Release Radar staging directory changed: ${path}`);
    }
  }
  const staged = join(parent, `.sculk-radar-${randomUUID()}.tmp`);
  const handle = await open(staged, "wx", 0o600);
  let stagedIdentity;
  async function requireStagedFile() {
    await requireStagingParent();
    const current = await lstat(staged);
    if (!current.isFile() || !stagedIdentity
      || current.dev !== stagedIdentity.dev || current.ino !== stagedIdentity.ino) {
      throw new Error(`Release Radar staging file changed: ${path}`);
    }
  }
  try {
    try {
      stagedIdentity = await handle.stat();
      await handle.chmod(attributes.mode & 0o777);
      await writeStaged(handle, replacement, path);
    } catch (error) {
      try {
        await handle.close();
      } catch (closeError) {
        error.message += `; staging close failed: ${closeError.message}`;
      }
      throw error;
    }
    await handle.close();
    await requireUnlinkedPath(workspace, path);
    if (!(await readFile(target)).equals(expected)) {
      throw new Error(`Release Radar source changed before replacement: ${path}`);
    }
    await requireStagedFile();
    await rename(staged, target);
  } catch (error) {
    try {
      await requireStagedFile();
      await unlink(staged);
    } catch (cleanupError) {
      if (cleanupError.code !== "ENOENT") {
        error.message += `; staging cleanup failed: ${cleanupError.message}`;
      }
    }
    throw error;
  }
}

const writeStagedFile = (handle, bytes) => handle.writeFile(bytes);

export async function executeMutationPlan(plan, mode, writeStaged = writeStagedFile) {
  if (!new Set(["dry-run", "apply"]).has(mode)) {
    throw new Error(`Unknown Release Radar mode: ${mode}`);
  }
  const grouped = new Map();
  for (const operation of plan.operations) {
    const list = grouped.get(operation.path) ?? [];
    list.push(operation);
    grouped.set(operation.path, list);
  }
  const prepared = [];
  for (const [path, operations] of [...grouped].sort(([left], [right]) => left.localeCompare(right, "en"))) {
    const absolute = await requireUnlinkedPath(plan.workspace, path);
    const original = await readFile(absolute);
    let next = original;
    for (const operation of operations) {
      if (operation.kind === "binary-write") {
        if (operations.length !== 1) throw new Error(`Binary mutation cannot be combined for ${path}`);
        next = Buffer.from(operation.bytes);
        const digest = createHash("sha256").update(next).digest("hex");
        if (digest !== operation.expectedSha256) {
          throw new Error(`Release Radar binary mutation SHA-256 mismatch for ${path}: expected ${operation.expectedSha256}, actual ${digest}`);
        }
        continue;
      }
      const text = next.toString("utf8");
      const actualCount = countOccurrences(text, operation.expected);
      if (actualCount !== operation.expectedCount) {
        throw new Error(`Release Radar expected ${operation.expectedCount} occurrence(s) in ${path}, found ${actualCount}`);
      }
      next = Buffer.from(text.split(operation.expected).join(operation.replacement), "utf8");
    }
    if (!original.equals(next)) prepared.push({ path, original, next, operations });
  }
  if (mode === "dry-run") {
    return { mode, changedFiles: prepared.map(item => item.path), mutations: prepared.flatMap(item => item.operations.map(operation => ({ path: item.path, reason: operation.reason }))) };
  }
  const written = [];
  try {
    for (const item of prepared) {
      await replaceFile(plan.workspace, item.path, item.original, item.next, writeStaged);
      written.push(item);
    }
  } catch (error) {
    const rollbackErrors = [];
    for (const item of written.reverse()) {
      try {
        await replaceFile(plan.workspace, item.path, item.next, item.original, writeStagedFile);
      } catch (rollbackError) {
        rollbackErrors.push(`${item.path}: ${rollbackError.message}`);
      }
    }
    if (rollbackErrors.length > 0) {
      error.message += `; rollback failures: ${rollbackErrors.join("; ")}`;
    }
    throw error;
  }
  return { mode, changedFiles: prepared.map(item => item.path), mutations: prepared.flatMap(item => item.operations.map(operation => ({ path: item.path, reason: operation.reason }))) };
}

export const applyInternals = Object.freeze({ matchSegment, countOccurrences });
