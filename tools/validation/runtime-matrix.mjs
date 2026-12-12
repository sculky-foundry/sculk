import { spawn } from "node:child_process";
import { createHash } from "node:crypto";
import { createReadStream } from "node:fs";
import { copyFile, lstat, mkdir, mkdtemp, open, readFile, realpath, rm, writeFile } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { parseArgs } from "node:util";
import { prepareEnvironment } from "./prepare-environment.mjs";

const ROOT = fileURLToPath(new URL("../../", import.meta.url));
const GRADLE_FLAGS = ["--console=plain", "--dependency-verification=strict"];
const VERSION = /^\d+\.\d+(?:\.\d+)?$/u;
const SHA256 = /^[0-9a-f]{64}$/u;
const CLIENT_CHECKS = ["startup", "saveAndReopen", "integratedShutdown", "lan", "renderer"];

export function selectVersions(catalogue, target, requested = []) {
  const available = catalogue.versions.filter(entry => entry.targets.includes(target));
  const selected = requested.length ? requested.map(id => {
    const entry = available.find(candidate => candidate.id === id);
    if (!entry) throw new Error(`No configured ${target.toUpperCase()} for exact version ${id}`);
    return entry;
  }) : available;
  if (!selected.length || selected.some(entry => !VERSION.test(entry.id))
    || new Set(selected.map(entry => entry.id)).size !== selected.length) {
    throw new Error("Select a non-empty set of distinct exact version IDs");
  }
  return selected;
}

export function serverConsent(options, localConsent) {
  if (options["accept-eula"] && options["preflight-only"]) {
    throw new Error("Select either --accept-eula or --preflight-only");
  }
  return !options["preflight-only"] && (options["accept-eula"] === true || localConsent === true);
}

export function serverOutcome(report, exitCode, version, acceptEula, runtimeSha256) {
  if (report.minecraftVersion !== version.id
    || report.officialSourceVersion !== (version.officialSourceVersion ?? version.id)
    || report.runtimeSha256 !== runtimeSha256 || !SHA256.test(report.buildSourceSha256)
    || report.currentSourceSha256 !== report.buildSourceSha256 || report.releaseEvidence !== false) {
    throw new Error("SERVER smoke report does not match this build");
  }
  if (acceptEula && exitCode === 0 && report.status === "pass") return "pass";
  if (!acceptEula && exitCode === 1 && report.status === "pending"
    && report.reason.startsWith("BLOCKED: real SERVER reached EULA preflight")) return "eula-preflight";
  if (exitCode !== 0 && report.status === "pending") return "pending";
  return "failed";
}

export function clientOutcome(report, exitCode, version, runtimeSha256) {
  if (report.version !== version.id || report.runtimeSha256 !== runtimeSha256) {
    throw new Error("CLIENT driver result does not match the installed runtime");
  }
  if (exitCode !== 0 || CLIENT_CHECKS.some(check => report.checks?.[check] === "fail")) return "failed";
  return CLIENT_CHECKS.every(check => report.checks?.[check] === "pass") ? "pass" : "pending";
}

async function json(file) {
  return JSON.parse(await readFile(file, "utf8"));
}

async function hash(file) {
  const digest = createHash("sha256");
  for await (const chunk of createReadStream(file)) digest.update(chunk);
  return digest.digest("hex");
}

async function logged(program, args, cwd, log) {
  const output = await open(log, "wx");
  try {
    return await new Promise((resolve, reject) => {
      const child = spawn(program, args, { cwd, stdio: ["ignore", output.fd, output.fd], windowsHide: true });
      child.once("error", reject);
      child.once("close", (code, signal) => signal ? reject(new Error(`Process ended with ${signal}`)) : resolve(code));
    });
  } finally {
    await output.close();
  }
}

async function requireSuccess(task, invoke) {
  const exitCode = await invoke;
  if (exitCode !== 0) throw new Error(`${task} exited with status ${exitCode}. See its log.`);
}

async function copyReports(from, to, names) {
  for (const name of names) {
    const input = path.join(from, name);
    const attributes = await lstat(input).catch(error => {
      if (error.code !== "ENOENT") throw error;
    });
    if (attributes?.isFile()) await copyFile(input, path.join(to, name));
  }
}

function installerArguments(parts, directory) {
  if (!directory) return `--args=${parts.join(" ")}`;
  if (directory.includes('"') || /[\r\n]/u.test(directory)) throw new Error("Invalid validation directory");
  return `--args=${parts.join(" ")} --minecraft-dir "${directory}"`;
}

function versionResult(version, target) {
  return {
    version: version.id,
    officialSourceVersion: version.officialSourceVersion ?? version.id,
    channel: version.releaseOnly ? "release" : "preview",
    adapters: { verified: 0, total: version.targetCompositions[target].length }
  };
}

async function server(version, state, context) {
  const { source, out, gradle, acceptEula } = context;
  const extra = version.releaseOnly ? [] : ["--experimental"];
  await requireSuccess("SERVER build", gradle(source, path.join(out, "build.log"), [
    ":installer:run", installerArguments(["--build-local-runtime", "--version", version.id, "--target", "server", ...extra])
  ]));
  const base = `sculk-${version.id}-server`;
  const runtimeDirectory = path.join(source, ".generated", "runtime", version.id, "server");
  state.runtimeSha256 = await hash(path.join(runtimeDirectory, `${base}.jar`));
  state.adapters.verified = state.adapters.total;
  await copyReports(runtimeDirectory, out, [`${base}.build-report.txt`]);
  const exitCode = await gradle(source, path.join(out, "test.log"), [
    "serverSmoke", `-PsculkSmokeVersion=${version.id}`, `-PsculkSmokeAcceptEula=${acceptEula}`
  ]);
  const evidence = path.join(source, "build", "reports", "sculk", "smoke", version.id);
  await copyReports(evidence, out, ["server-smoke.json", "licence-preflight.log", "first-start.log", "reopen.log", "java-identity.log"]);
  const report = await json(path.join(out, "server-smoke.json"));
  state.status = serverOutcome(report, exitCode, version, acceptEula, state.runtimeSha256);
  state.reason = report.reason;
}

async function client(version, state, context) {
  const { source, fixture, out, gradle, driver } = context;
  const prepared = await prepareEnvironment(source, version.id, fixture);
  const extra = version.releaseOnly ? [] : ["--experimental"];
  const invokeInstaller = (name, parts) => gradle(source, path.join(out, name), [
    ":installer:run", installerArguments([...parts, "--version", version.id, ...extra], prepared.minecraftDirectory)
  ]);
  await requireSuccess("CLIENT build and installation", invokeInstaller("build-install.log", ["--install-client"]));
  await requireSuccess("CLIENT installation verification", invokeInstaller("verify.log", ["verify", "--target", "client"]));
  const installedId = `sculk-${version.id}${version.releaseOnly ? "" : "-preview"}`;
  const installed = path.join(prepared.minecraftDirectory, "versions", installedId, `${installedId}.jar`);
  state.runtimeSha256 = await hash(installed);
  state.adapters.verified = state.adapters.total;
  state.installation = "pass";
  if (!driver) {
    state.status = "pending";
    state.reason = "CLIENT is built, installed and verified. Gameplay requires a driver in an authenticated isolated launcher session.";
    return;
  }

  const requestPath = path.join(out, "client-request.json");
  const resultPath = path.join(out, "client-result.json");
  await writeFile(requestPath, JSON.stringify({
    version: version.id, officialSourceVersion: version.officialSourceVersion ?? version.id,
    runtimeSha256: state.runtimeSha256, installedId, minecraftDirectory: prepared.minecraftDirectory,
    resultPath, checks: CLIENT_CHECKS, reportDirectory: out
  }, null, 2) + "\n", { flag: "wx" });
  state.retainedLauncher = prepared.minecraftDirectory;
  console.log(`CLIENT ${version.id} handed to the driver: ${requestPath}`);
  const exitCode = await logged(process.execPath, [driver, requestPath], prepared.root, path.join(out, "test.log"));
  const result = await json(resultPath);
  if (await hash(installed) !== state.runtimeSha256) throw new Error("CLIENT runtime changed during execution");
  state.status = clientOutcome(result, exitCode, version, state.runtimeSha256);
  if (result.keepWorkspace !== true) delete state.retainedLauncher;
  else if (state.status === "pass") state.status = "pending";
  state.reason = result.reason;
  state.checks = result.checks;
}

async function reportParent(repository) {
  let directory = repository;
  for (const name of ["build", "reports", "sculk", "runtime-matrix"]) {
    directory = path.join(directory, name);
    await mkdir(directory).catch(error => { if (error.code !== "EEXIST") throw error; });
    if (!(await lstat(directory)).isDirectory()) throw new Error(`Invalid report directory: ${directory}`);
  }
  return directory;
}

async function run(options, target) {
  if (!process.env.JAVA_HOME) throw new Error("Set JAVA_HOME to JDK 26 before running runtime validation");
  if ((target === "client" && (options["accept-eula"] || options["preflight-only"]))
    || (target === "server" && options["client-driver"])) {
    throw new Error("EULA options apply to SERVER and --client-driver applies to CLIENT");
  }
  const repository = await realpath(ROOT);
  const local = target === "server" ? await json(path.join(repository, ".agents", "runtime-test.json")).catch(error => {
    if (error.code !== "ENOENT") throw error;
  }) : undefined;
  const acceptEula = target === "server" && serverConsent(options, local?.acceptServerEula);
  const driver = options["client-driver"] && await realpath(options["client-driver"]);
  const requested = options.version ?? [];
  const cataloguePath = path.join("manifests", "supported-versions.json");
  selectVersions(await json(path.join(repository, cataloguePath)), target, requested);
  const exe = name => path.join(process.env.JAVA_HOME, "bin", name + (process.platform === "win32" ? ".exe" : ""));
  const gradle = (workspace, log, args) => logged(exe("java"), [
    "-Xmx64m", "-Xms64m", "-Dorg.gradle.appname=gradlew", "-jar",
    path.join(workspace, "gradle", "wrapper", "gradle-wrapper.jar"), ...GRADLE_FLAGS, ...args
  ], workspace, log);
  const parent = await realpath(os.tmpdir());
  const relativeParent = path.relative(repository, parent);
  if (relativeParent === "" || (!path.isAbsolute(relativeParent)
    && relativeParent !== ".." && !relativeParent.startsWith(".." + path.sep))) {
    throw new Error("The temporary directory must be outside the repository");
  }
  const output = await mkdtemp(path.join(await reportParent(repository), `${target}-`));
  const report = { target, platform: `${process.platform}-${process.arch}`, releaseEvidence: false, results: [] };
  if (target === "server") report.acceptEula = acceptEula;
  const fixture = await mkdtemp(path.join(parent, "sculk-runtime-matrix-"));
  const source = path.join(fixture, "source");
  let extracted = false;
  let failure;
  try {
    await requireSuccess("Source package verification", gradle(repository, path.join(output, "source-package.log"), [
      "verifyGradleWrapperIntegrity", "verifySourceAuditArchive"
    ]));
    const properties = await readFile(path.join(repository, "gradle.properties"), "utf8");
    const sculkVersion = properties.match(/^sculkVersion=(\d+\.\d+\.\d+)\r?$/mu)?.[1];
    if (!sculkVersion) throw new Error("Could not identify the source archive version");
    const archive = path.join(repository, "build", "distributions", `sculk-${sculkVersion}-source-audit.zip`);
    const snapshot = path.join(fixture, "source.zip");
    await copyFile(archive, snapshot);
    report.sourceArchiveSha256 = await hash(snapshot);
    await mkdir(source);
    await requireSuccess("Source extraction", logged(exe("jar"), ["xf", snapshot], source, path.join(output, "extraction.log")));
    extracted = true;
    await requireSuccess("Initial isolated hygiene", gradle(source, path.join(output, "hygiene-before.log"), [
      "workspaceHygiene", "-PsculkHygieneMode=dry-run"
    ]));
    const selected = selectVersions(await json(path.join(source, cataloguePath)), target, requested);
    for (const version of selected) {
      const state = versionResult(version, target);
      const out = path.join(output, version.id);
      await mkdir(out);
      try {
        const execute = target === "server" ? server : client;
        await execute(version, state, { source, fixture, out, gradle, driver, acceptEula });
      } catch (error) {
        state.status = "failed";
        state.reason = error.message;
      }
      report.results.push(state);
      console.log(`${target.toUpperCase()} ${version.id} (${state.officialSourceVersion}) ${state.status}. Adapters verified: ${state.adapters.verified}/${state.adapters.total}`);
      if (state.retainedLauncher) {
        report.retainedWorkspace = fixture;
        console.log(`Stopping the matrix while CLIENT closure is unconfirmed: ${state.retainedLauncher}`);
        for (const remaining of selected.slice(report.results.length)) {
          report.results.push({
            ...versionResult(remaining, target),
            status: "pending", reason: "Earlier CLIENT session closure remains unconfirmed."
          });
        }
        break;
      }
    }
  } catch (error) {
    failure = error;
    report.error = error.message;
  } finally {
    try {
      if (extracted) await requireSuccess("Final isolated hygiene", gradle(source, path.join(output, "hygiene-after.log"), [
        "workspaceHygiene", "-PsculkHygieneMode=apply", "verifyNoMinecraftArtifacts"
      ]));
      report.hygiene = extracted ? "pass" : "not-run";
    } catch (error) {
      report.hygiene = "failed";
      report.cleanupError = error.message;
      failure ??= error;
    }
    try {
      if (await realpath(fixture) !== fixture || path.dirname(fixture) !== parent) throw new Error("Temporary workspace identity changed");
      if (!report.retainedWorkspace) await rm(fixture, { recursive: true });
    } catch (error) {
      report.disposalError = error.message;
      failure ??= error;
    }
    await writeFile(path.join(output, "matrix.json"), JSON.stringify(report, null, 2) + "\n", { flag: "wx" });
    console.log(`Reports: ${output}`);
  }
  if (failure) throw failure;
  const verified = report.results.reduce((sum, result) => sum + result.adapters.verified, 0);
  const total = report.results.reduce((sum, result) => sum + result.adapters.total, 0);
  console.log(`${target.toUpperCase()} adapters verified: ${verified}/${total}`);
  return report.results.some(result => result.status === "failed") ? 1
    : report.results.some(result => result.status === "pending") ? 2 : 0;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    const { values, positionals } = parseArgs({ allowPositionals: true, options: {
      version: { type: "string", multiple: true },
      "accept-eula": { type: "boolean" },
      "preflight-only": { type: "boolean" },
      "client-driver": { type: "string" }
    } });
    const [target] = positionals;
    if (positionals.length !== 1 || !["server", "client"].includes(target)) {
      throw new Error("Usage: node tools/validation/runtime-matrix.mjs <server|client> [--version <id>] [--accept-eula | --preflight-only | --client-driver <script>]");
    }
    process.exitCode = await run(values, target);
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
