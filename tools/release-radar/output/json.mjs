import { lstat, mkdir, writeFile } from "node:fs/promises";
import { dirname, isAbsolute, relative, resolve, sep } from "node:path";

function requireBuildReport(workspace, path) {
  const absolute = resolve(workspace, path);
  const rel = relative(resolve(workspace, "build", "reports", "sculk"), absolute);
  if (rel.startsWith(".." + sep) || rel === ".." || isAbsolute(rel)) {
    throw new Error(`Release Radar report must remain under build/reports/sculk: ${path}`);
  }
  return absolute;
}

async function requireUnlinkedExistingPath(workspace, path) {
  const root = resolve(workspace);
  const rel = relative(root, path);
  let current = root;
  for (const segment of rel.split(sep).filter(Boolean)) {
    current = resolve(current, segment);
    try {
      const attributes = await lstat(current);
      if (attributes.isSymbolicLink()) {
        throw new Error(`Release Radar report path contains a link: ${path}`);
      }
    } catch (error) {
      if (error?.code === "ENOENT") return;
      throw error;
    }
  }
}

async function prepareBuildReport(workspace, path) {
  const absolute = requireBuildReport(workspace, path);
  await requireUnlinkedExistingPath(workspace, dirname(absolute));
  await mkdir(dirname(absolute), { recursive: true });
  await requireUnlinkedExistingPath(workspace, absolute);
  return absolute;
}

export async function writeJsonReport(workspace, path, report) {
  const absolute = await prepareBuildReport(workspace, path);
  await writeFile(absolute, JSON.stringify(report, null, 2) + "\n", "utf8");
  return absolute;
}

export const jsonOutputInternals = Object.freeze({ requireBuildReport, prepareBuildReport });
