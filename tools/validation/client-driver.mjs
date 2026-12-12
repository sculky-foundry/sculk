import { lstat, readFile, readdir, realpath, writeFile } from "node:fs/promises";
import path from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";

const MAX_LOG = 8 * 1024 * 1024;
const MARKER = /\[Sculk\]\[(?:INFO|WARN|ERROR)\]\[(CLIENT_RUNTIME_ACTIVE|CLIENT_CHUNK_DECODE_SESSION_FAILED|LOGICAL_SERVER_LANE_ACTIVE|LOGICAL_SERVER_LANE_STOPPED)\] component=([a-z-]+) version=([0-9.]+) target=client\b/gu;
const INTEGRATED = "integrated-logical-server";
const ACTIVE = "LOGICAL_SERVER_LANE_ACTIVE";
const STOPPED = "LOGICAL_SERVER_LANE_STOPPED";

export function clientEvents(log, version) {
  return [...log.matchAll(MARKER)]
    .filter(([, code, component, exact]) => exact === version && (
      ((code === ACTIVE || code === STOPPED) && component === INTEGRATED)
      || (code === "CLIENT_RUNTIME_ACTIVE" && component === "client-runtime")
      || (code === "CLIENT_CHUNK_DECODE_SESSION_FAILED" && component === "client-chunk-decode")
    ))
    .map(([, code]) => code);
}

export function observedClientChecks(first, final) {
  const events = final.events.filter(event => event === ACTIVE || event === STOPPED);
  const bootstrapped = final.events.includes("CLIENT_RUNTIME_ACTIVE");
  const decoderFailed = final.events.includes("CLIENT_CHUNK_DECODE_SESSION_FAILED");
  const before = first?.events.filter(event => event === ACTIVE || event === STOPPED);
  const twoSessions = bootstrapped && before?.join(",") === [ACTIVE, STOPPED].join(",")
    && events.join(",") === [ACTIVE, STOPPED, ACTIVE, STOPPED].join(",");
  const sameLog = Boolean(first) && first.events.every((event, index) => final.events[index] === event);
  const reopened = twoSessions && sameLog && first.world && first.world === final.world;
  return {
    startup: bootstrapped ? "pass" : "pending",
    saveAndReopen: reopened ? "pass" : "pending",
    integratedShutdown: decoderFailed ? "fail" : reopened ? "pass" : "pending",
    lan: "pending",
    renderer: "pending"
  };
}

async function attributes(file) {
  return lstat(file).catch(error => {
    if (error.code !== "ENOENT") throw error;
  });
}

async function readRegular(file, limit) {
  const item = await attributes(file);
  if (!item) return;
  if (!item.isFile() || item.size > limit || await realpath(file) !== file) {
    throw new Error(`Expected a bounded regular file in the CLIENT test workspace: ${path.basename(file)}`);
  }
  return readFile(file, "utf8");
}

async function snapshot(minecraft, version) {
  const log = await readRegular(path.join(minecraft, "logs", "latest.log"), MAX_LOG);
  const events = clientEvents(log ?? "", version);
  const saves = path.join(minecraft, "saves");
  const savesDirectory = await attributes(saves);
  if (!savesDirectory) return { events };
  if (!savesDirectory.isDirectory() || await realpath(saves) !== saves) {
    throw new Error("Expected an unlinked CLIENT saves directory");
  }
  const worlds = (await readdir(saves, { withFileTypes: true })).filter(entry => entry.isDirectory());
  if (worlds.length > 1) throw new Error("CLIENT driver expects one disposable world per run");
  if (worlds.length === 0) return { events };
  const level = path.join(saves, worlds[0].name, "level.dat");
  const item = await attributes(level);
  if (!item) return { events };
  if (!item.isFile() || await realpath(level) !== level) throw new Error("Expected an unlinked level.dat");
  return { events, world: worlds[0].name };
}

async function loadRequest(requestPath) {
  const requestFile = await realpath(requestPath);
  const reportDirectory = path.dirname(requestFile);
  const request = JSON.parse(await readRegular(requestFile, 16_384));
  if (!/^\d+\.\d+(?:\.\d+)?$/u.test(request.version) || !/^[0-9a-f]{64}$/u.test(request.runtimeSha256)
    || request.resultPath !== path.join(reportDirectory, "client-result.json")) {
    throw new Error("Invalid CLIENT matrix request");
  }
  const minecraft = await realpath(request.minecraftDirectory);
  if (minecraft !== request.minecraftDirectory || path.basename(minecraft) !== "minecraft") {
    throw new Error("CLIENT driver requires a real isolated launcher directory");
  }
  const workspace = JSON.parse(await readRegular(path.join(path.dirname(minecraft), "workspace.json"), 32_768));
  if (workspace.kind !== "sculk-isolated-validation" || workspace.minecraftDirectory !== minecraft
    || workspace.version !== request.version || workspace.officialSourceVersion !== request.officialSourceVersion) {
    throw new Error("CLIENT launcher directory does not match the isolated validation marker");
  }
  return { request, minecraft, reportDirectory };
}

async function closed(reportDirectory) {
  const marker = await readRegular(path.join(reportDirectory, "client-closed.txt"), 32);
  return /^closed\r?\n$/u.test(marker ?? "");
}

async function run(requestPath) {
  const { request, minecraft, reportDirectory } = await loadRequest(requestPath);
  const seconds = Number(process.env.SCULK_CLIENT_DRIVER_SECONDS ?? "300");
  if (!Number.isSafeInteger(seconds) || seconds < 1 || seconds > 900) throw new Error("Invalid CLIENT driver time limit");
  const initial = await snapshot(minecraft, request.version);
  if (initial.events.length || initial.world) throw new Error("Start the CLIENT driver before launching the isolated game");
  const handoffPath = path.join(reportDirectory, "client-handoff.json");
  await writeFile(handoffPath, JSON.stringify({
    minecraftDirectory: minecraft, installedId: request.installedId, timeoutSeconds: seconds,
    closeMarker: path.join(reportDirectory, "client-closed.txt"),
    instructions: "Select the exact isolated profile, create one disposable world, save and quit, reopen the same world and save and quit again in the same game process. Close the game and test launcher before acknowledging closure."
  }, null, 2) + "\n", { flag: "wx" });
  console.log(`CLIENT session instructions: ${handoffPath}`);
  const deadline = Date.now() + seconds * 1_000;
  let first;
  let final = initial;
  let sessionClosed = false;
  let observationError;
  try {
    do {
      final = await snapshot(minecraft, request.version);
      const lanes = final.events.filter(event => event === ACTIVE || event === STOPPED);
      if (!first && final.world && lanes.join(",") === [ACTIVE, STOPPED].join(",")) {
        first = final;
        console.log("First integrated-server shutdown and saved world observed. Reopen the same world.");
      }
      sessionClosed = await closed(reportDirectory);
      if (sessionClosed) final = await snapshot(minecraft, request.version);
      if (!sessionClosed && Date.now() < deadline) await delay(300);
    } while (!sessionClosed && Date.now() < deadline);
  } catch (error) {
    observationError = error.message;
  }
  const checks = observedClientChecks(first, final);
  await writeFile(path.join(reportDirectory, "client-events.log"), final.events.join("\n") + "\n", { flag: "wx" });
  await writeFile(request.resultPath, JSON.stringify({
    version: request.version, runtimeSha256: request.runtimeSha256, checks,
    keepWorkspace: !sessionClosed,
    reason: observationError ?? (sessionClosed
      ? "Recorded CLIENT and integrated-server lifecycle. LAN and visual rendering observations remain pending."
      : "Timed out waiting for the isolated launcher and game to close.")
  }, null, 2) + "\n", { flag: "wx" });
  if (observationError) process.exitCode = 1;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    if (process.argv.length !== 3) throw new Error("Usage: node client-driver.mjs <client-request.json>");
    await run(process.argv[2]);
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
