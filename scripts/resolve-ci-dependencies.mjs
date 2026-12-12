import { spawnSync } from "node:child_process";
import { resolve } from "node:path";
import { setTimeout as sleep } from "node:timers/promises";
import { fileURLToPath } from "node:url";

const delays = [15_000, 45_000];
const transientDownload = /(?:status code|response code:?) (?:408|429|500|502|503|504)\b|(?:connect|read) timed out|connection (?:reset|timed out)|temporary failure in name resolution/iu;
const integrityFailure = /verification failed|checksum mismatch|does not match the expected|dependency lock state/iu;

function resolveDependencies() {
  const result = spawnSync("java", [
    "-jar", "gradle/wrapper/gradle-wrapper.jar", "--console=plain",
    "--dependency-verification=strict", "resolveCiDependencies"
  ], { encoding: "utf8", maxBuffer: 8 * 1024 * 1024 });
  if (result.error) throw result.error;
  process.stdout.write(result.stdout);
  process.stderr.write(result.stderr);
  if (result.signal) throw new Error("Gradle was interrupted by " + result.signal);
  return { status: result.status, output: result.stdout + "\n" + result.stderr };
}

export async function resolveWithRetry(run = resolveDependencies, wait = sleep) {
  for (let attempt = 0; ; attempt++) {
    const { status, output } = run();
    if (status === 0 || attempt === delays.length || integrityFailure.test(output)
        || !transientDownload.test(output)) {
      return status;
    }
    const delay = delays[attempt];
    console.warn("Dependency download failed. Retrying in " + delay / 1000 + " seconds.");
    await wait(delay);
  }
}

if (resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  process.exitCode = await resolveWithRetry();
}
