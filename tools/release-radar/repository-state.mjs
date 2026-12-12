import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { lstat, readFile, realpath } from "node:fs/promises";
import { isAbsolute, relative, resolve, sep } from "node:path";
import { parseJsonStrict, ReleaseRadarSourceError, requireUniqueRecords } from "./network.mjs";

function invariantPath(value) {
  return value.split(sep).join("/");
}

function requireInside(workspace, candidate, description) {
  const rel = relative(workspace, candidate);
  if (rel === "" || (!rel.startsWith(".." + sep) && rel !== ".." && !isAbsolute(rel))) {
    return candidate;
  }
  throw new Error(`${description} escapes the Sculk workspace: ${candidate}`);
}

async function readTracked(workspace, tracked, path) {
  if (!tracked.has(path)) {
    throw new Error(`Required tracked repository file is missing: ${path}`);
  }
  const absolute = requireInside(workspace, resolve(workspace, path), "Tracked path");
  const attributes = await lstat(absolute);
  if (!attributes.isFile() || attributes.isSymbolicLink()) {
    throw new Error(`Tracked repository input must be an unlinked regular file: ${path}`);
  }
  return readFile(absolute, "utf8");
}

async function readTrackedBytes(workspace, tracked, path) {
  if (!tracked.has(path)) {
    throw new Error(`Required tracked repository file is missing: ${path}`);
  }
  const absolute = requireInside(workspace, resolve(workspace, path), "Tracked path");
  const attributes = await lstat(absolute);
  if (!attributes.isFile() || attributes.isSymbolicLink()) {
    throw new Error(`Tracked repository input must be an unlinked regular file: ${path}`);
  }
  return readFile(absolute);
}

function listTrackedFiles(workspace) {
  const output = execFileSync(
    "git",
    ["-c", `safe.directory=${invariantPath(workspace)}`, "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
    { cwd: workspace, encoding: "utf8", windowsHide: true }
  );
  const paths = output.split("\0").filter(Boolean).map(path => path.replaceAll("\\", "/"));
  const deleted = new Set(execFileSync(
    "git",
    ["-c", `safe.directory=${invariantPath(workspace)}`, "ls-files", "-z", "--deleted"],
    { cwd: workspace, encoding: "utf8", windowsHide: true }
  ).split("\0").filter(Boolean).map(path => path.replaceAll("\\", "/")));
  if (paths.length === 0) {
    throw new Error("Git-aware repository inventory is empty");
  }
  return new Set(paths.filter(path => !deleted.has(path)));
}

function parseProperties(text) {
  const properties = new Map();
  for (const rawLine of text.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith("#") || line.startsWith("!")) continue;
    const separator = line.search(/(?<!\\)[=:]/);
    if (separator < 1) continue;
    const key = line.slice(0, separator).trim();
    const value = line.slice(separator + 1).trim().replaceAll("\\:", ":");
    if (properties.has(key)) {
      throw new Error(`Duplicate property ${key}`);
    }
    properties.set(key, value);
  }
  return properties;
}

function lineNumber(text, offset) {
  return text.slice(0, offset).split(/\r?\n/).length;
}

function discoverWorkflow(path, text) {
  const actions = [];
  const actionPattern = /^\s*-?\s*uses:\s*([A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+(?:\/[A-Za-z0-9_.-]+)*)@([^\s#]+)(?:\s*#\s*(\S+))?\s*$/gm;
  for (const match of text.matchAll(actionPattern)) {
    const action = match[1];
    const repository = action.split("/").slice(0, 2).join("/");
    actions.push({
      path,
      line: lineNumber(text, match.index),
      action,
      repository,
      reference: match[2],
      versionComment: match[3] ?? null,
      raw: match[0]
    });
  }

  const runners = [];
  const runnerPattern = /^\s*runs-on:\s*([^#\r\n]+?)\s*$/gm;
  for (const match of text.matchAll(runnerPattern)) {
    runners.push({ path, line: lineNumber(text, match.index), value: match[1].trim() });
  }

  const javaVersions = [];
  const javaPattern = /^\s*java-version:\s*["']?([^\s"'#]+)["']?\s*$/gm;
  for (const match of text.matchAll(javaPattern)) {
    javaVersions.push({ path, line: lineNumber(text, match.index), value: match[1] });
  }

  const nodeVersions = [];
  const nodePattern = /^\s*node-version:\s*["']?([^\s"'#]+)["']?\s*$/gm;
  for (const match of text.matchAll(nodePattern)) {
    if (!match[1].startsWith("${{")) {
      nodeVersions.push({ path, line: lineNumber(text, match.index), value: match[1] });
    }
  }
  const matrixPattern = /^\s*node:\s*\[([^\]]+)]\s*$/gm;
  for (const match of text.matchAll(matrixPattern)) {
    for (const value of match[1].split(",").map(item => item.trim().replace(/^['"]|['"]$/g, ""))) {
      if (/^\d+$/.test(value)) {
        nodeVersions.push({ path, line: lineNumber(text, match.index), value, matrix: true });
      }
    }
  }
  return { path, text, actions, runners, javaVersions, nodeVersions };
}

function discoverDependencies(buildFiles) {
  const dependencies = [];
  const pattern = /\b(?:api|implementation|compileOnly|runtimeOnly|annotationProcessor|testImplementation|testCompileOnly|testRuntimeOnly)\s*\(\s*["']([^:"']+):([^:"']+):([^"']+)["']\s*\)/g;
  for (const file of buildFiles) {
    for (const match of file.text.matchAll(pattern)) {
      dependencies.push({
        path: file.path,
        line: lineNumber(file.text, match.index),
        group: match[1],
        artifact: match[2],
        version: match[3],
        coordinate: `${match[1]}:${match[2]}`,
        raw: match[0]
      });
    }
  }
  requireUniqueRecords(dependencies, dependency => `${dependency.path}:${dependency.line}`, "Gradle dependencies");
  return dependencies.sort((left, right) => left.coordinate.localeCompare(right.coordinate, "en") || left.path.localeCompare(right.path, "en"));
}

function resolvePatchContract(document, templatesByPath) {
  const inherited = document.inherits ? templatesByPath.get(document.inherits)?.steps ?? [] : [];
  if (document.inherits && !templatesByPath.has(document.inherits)) {
    throw new Error(`Patch set inherits missing tracked template: ${document.inherits}`);
  }
  const overrides = new Map((document.stepOverrides ?? []).map(step => [step.id, step]));
  if (document.removedSteps !== undefined && !document.inherits) {
    throw new Error("Patch removals require an inherited template");
  }
  const inheritedIds = new Set(inherited.map(step => step.id));
  const removed = new Set();
  for (const id of document.removedSteps ?? []) {
    if (removed.has(id) || !inheritedIds.delete(id)) {
      throw new Error(`Patch removal ${id} does not match a remaining inherited step`);
    }
    removed.add(id);
  }
  const resolved = inherited.filter(step => !removed.has(step.id))
    .map(step => ({ ...step, ...(overrides.get(step.id) ?? {}) }));
  for (const id of overrides.keys()) {
    if (!inheritedIds.has(id)) {
      throw new Error(`Patch override ${id} does not match an inherited step`);
    }
  }
  return [...resolved, ...(document.steps ?? [])];
}

function surfaceFromSteps(steps) {
  const classes = new Map();
  const resources = new Set();
  for (const step of steps) {
    if (typeof step.targetClass === "string") {
      const entry = classes.get(step.targetClass) ?? { className: step.targetClass, expectedClassSha256: new Set(), members: [] };
      if (typeof step.expectedClassSha256 === "string") entry.expectedClassSha256.add(step.expectedClassSha256);
      if (typeof step.methodName === "string" || typeof step.methodDescriptor === "string") {
        entry.members.push({
          methodName: step.methodName ?? null,
          methodDescriptor: step.methodDescriptor ?? null,
          expectedOpcode: step.expectedOpcode ?? null,
          expectedInvokeOwner: step.expectedInvokeOwner ?? null,
          expectedInvokeName: step.expectedInvokeName ?? null,
          expectedInvokeDescriptor: step.expectedInvokeDescriptor ?? null,
          expectedInvokeOffset: step.expectedInvokeOffset ?? null
        });
      }
      classes.set(step.targetClass, entry);
    }
    for (const property of ["target", "targetEntry", "resource", "shaderPath"]) {
      if (typeof step[property] === "string" && /(?:assets\/|shaders?\/|\.json$|\.png$|\.glsl$|\.fsh$)/i.test(step[property])) {
        resources.add(step[property]);
      }
    }
  }
  return {
    classes: [...classes.values()].map(entry => ({
      ...entry,
      expectedClassSha256: [...entry.expectedClassSha256].sort(),
      members: entry.members.sort((left, right) => JSON.stringify(left).localeCompare(JSON.stringify(right), "en"))
    })).sort((left, right) => left.className.localeCompare(right.className, "en")),
    resources: [...resources].sort()
  };
}

async function discoverMinecraft(workspace, tracked, supportedVersions) {
  const templatePaths = [...tracked].filter(path => /^patches\/templates\/.*\.json$/.test(path)).sort();
  const templatesByPath = new Map();
  for (const path of templatePaths) {
    templatesByPath.set(path, parseJsonStrict(await readTracked(workspace, tracked, path)));
  }
  const adapters = [];
  for (const version of supportedVersions.versions) {
    for (const target of version.targets) {
      for (const composition of version.targetCompositions[target]) {
        const directory = composition.patchSet;
        const adapterPath = `${directory}/adapter.json`;
        const patchSetPath = `${directory}/patch-set.json`;
        const runtimePath = `${directory}/runtime.properties`;
        const adapterText = await readTracked(workspace, tracked, adapterPath);
        const patchSetText = await readTracked(workspace, tracked, patchSetPath);
        const adapter = parseJsonStrict(adapterText);
        const patchSet = parseJsonStrict(patchSetText);
        const runtime = await readTracked(workspace, tracked, runtimePath);
        const steps = resolvePatchContract(patchSet, templatesByPath);
        adapters.push({
          minecraftVersion: version.id,
          officialSourceVersion: version.officialSourceVersion ?? version.id,
          target,
          component: composition.component,
          side: patchSet.side,
          adapterPath,
          patchSetPath,
          runtimePath,
          adapterText,
          patchSetText,
          adapter,
          patchSet,
          runtime,
          touchSurface: surfaceFromSteps(steps)
        });
      }
    }
  }
  return adapters;
}

export async function discoverRepositoryState(workspaceInput) {
  const workspace = await realpath(workspaceInput);
  const tracked = listTrackedFiles(workspace);
  const rootBuild = await readTracked(workspace, tracked, "build.gradle.kts");
  const gradleProperties = parseProperties(await readTracked(workspace, tracked, "gradle.properties"));
  const wrapperPropertiesText = await readTracked(workspace, tracked, "gradle/wrapper/gradle-wrapper.properties");
  const wrapperProperties = parseProperties(wrapperPropertiesText);
  const wrapperUrl = wrapperProperties.get("distributionUrl");
  const wrapperMatch = /gradle-([0-9][0-9A-Za-z.-]*)-bin\.zip$/.exec(wrapperUrl ?? "");
  if (!wrapperMatch) throw new Error(`Cannot discover Gradle version from ${wrapperUrl}`);
  const wrapperJarPath = "gradle/wrapper/gradle-wrapper.jar";
  const wrapperJarSha256 = createHash("sha256")
    .update(await readTrackedBytes(workspace, tracked, wrapperJarPath))
    .digest("hex");

  const workflowPaths = [...tracked].filter(path => /^\.github\/workflows\/[^/]+\.ya?ml$/.test(path)).sort();
  const workflows = [];
  for (const path of workflowPaths) {
    workflows.push(discoverWorkflow(path, await readTracked(workspace, tracked, path)));
  }
  const allActions = workflows.flatMap(workflow => workflow.actions);
  for (const action of allActions) {
    if (!/^[0-9a-f]{40}$/.test(action.reference)) {
      throw new ReleaseRadarSourceError("SCHEMA_FAILURE", `External action is not pinned to a full commit SHA at ${action.path}:${action.line}`);
    }
  }

  const buildPaths = [...tracked].filter(path => path === "build.gradle.kts" || path.endsWith("/build.gradle.kts")).sort();
  const buildFiles = [];
  for (const path of buildPaths) {
    buildFiles.push({ path, text: path === "build.gradle.kts" ? rootBuild : await readTracked(workspace, tracked, path) });
  }

  const supportedVersionsText = await readTracked(workspace, tracked, "manifests/supported-versions.json");
  const validationStatusText = await readTracked(workspace, tracked, "manifests/validation-status.json");
  const supportedVersions = parseJsonStrict(supportedVersionsText);
  const validationStatus = parseJsonStrict(validationStatusText);
  const javaPins = workflows.flatMap(workflow => workflow.javaVersions).map(pin => pin.value);
  const uniqueJavaPins = [...new Set(javaPins)];
  if (uniqueJavaPins.length !== 1) {
    throw new ReleaseRadarSourceError("UPSTREAM_AMBIGUITY", `Repository has conflicting JDK pins: ${uniqueJavaPins.join(", ")}`);
  }
  const releaseWorkflow = workflows.find(workflow => workflow.path === ".github/workflows/release.yml");
  const releaseNodePins = [...new Set((releaseWorkflow?.nodeVersions ?? []).map(pin => pin.value))];
  if (releaseNodePins.length !== 1) {
    throw new ReleaseRadarSourceError("UPSTREAM_AMBIGUITY", `Release workflow has conflicting Node pins: ${releaseNodePins.join(", ")}`);
  }
  const nodeFloor = Math.min(...workflows.flatMap(workflow => workflow.nodeVersions).map(pin => Number(pin.value)));
  if (!Number.isInteger(nodeFloor) || nodeFloor <= 0) throw new Error("Missing Node tooling workflow pin");
  const previewVersions = supportedVersions.versions.filter(version => !version.releaseOnly);
  if (previewVersions.length > 1) {
    throw new Error(`Release Radar supports at most one tracked preview adapter, found ${previewVersions.length}`);
  }
  const recommended = supportedVersions.versions.filter(version => version.installerStatus === "recommended");
  if (recommended.length !== 1 || !recommended[0].releaseOnly) {
    throw new Error("Release Radar requires exactly one stable recommended Minecraft version");
  }

  return Object.freeze({
    workspace,
    tracked,
    rootBuild,
    gradle: {
      version: wrapperMatch[1],
      distributionUrl: wrapperUrl,
      distributionSha256: wrapperProperties.get("distributionSha256Sum"),
      wrapperPropertiesText,
      wrapperJarPath,
      wrapperJarSha256
    },
    java: {
      feature: Number(gradleProperties.get("sculkJavaVersion")),
      exactVersion: uniqueJavaPins[0],
      pins: workflows.flatMap(workflow => workflow.javaVersions)
    },
    node: {
      engineFloor: nodeFloor,
      productionLine: Number(releaseNodePins[0]),
      pins: workflows.flatMap(workflow => workflow.nodeVersions)
    },
    workflows,
    actions: allActions,
    runners: workflows.flatMap(workflow => workflow.runners),
    dependencies: discoverDependencies(buildFiles),
    buildFiles,
    minecraft: {
      supportedVersions,
      supportedVersionsText,
      validationStatus,
      validationStatusText,
      stableVersions: supportedVersions.versions.filter(version => version.releaseOnly),
      recommendedStable: recommended[0],
      trackedPreview: previewVersions[0] ?? null,
      adapters: await discoverMinecraft(workspace, tracked, supportedVersions)
    }
  });
}

export const repositoryInternals = Object.freeze({
  parseProperties,
  discoverWorkflow,
  discoverDependencies,
  surfaceFromSteps,
  resolvePatchContract
});
