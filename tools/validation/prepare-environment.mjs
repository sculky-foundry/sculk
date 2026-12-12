import { mkdtemp, mkdir, readFile, realpath, writeFile } from "node:fs/promises";
import os from "node:os";
import { createHash } from "node:crypto";
import path from "node:path";
import { fileURLToPath } from "node:url";

const ps = value => "'" + value.replaceAll("'", "''") + "'";
const sh = value => "'" + value.replaceAll("'", "'\"'\"'") + "'";

async function officialBytes(url, fetcher) {
  const address = new URL(url);
  if (address.origin !== "https://piston-meta.mojang.com" || address.username || address.password) {
    throw new Error("Version metadata must use the official Mojang metadata origin");
  }
  const response = await fetcher(address, { redirect: "error", signal: AbortSignal.timeout(30000) });
  if (!response.ok || !response.body) throw new Error("Official version metadata request failed");
  const reader = response.body.getReader();
  const chunks = [];
  let size = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      size += value.byteLength;
      if (size > 8 * 1024 * 1024) throw new Error("Official metadata exceeds 8 MiB");
      chunks.push(Buffer.from(value));
    }
  } finally {
    await reader.cancel();
    reader.releaseLock();
  }
  return Buffer.concat(chunks);
}

export async function prepareEnvironment(workspace, versionId, temporaryBase = os.tmpdir(), fetcher = fetch) {
  const repository = await realpath(workspace);
  const catalogue = JSON.parse(await readFile(path.join(repository, "manifests/supported-versions.json"), "utf8"));
  const version = versionId
    ? catalogue.versions.find(entry => entry.id === versionId)
    : catalogue.versions.find(entry => entry.installerStatus === "recommended");
  if (!version || !version.targets.includes("client") || !version.targets.includes("server")) {
    throw new Error("Select a configured version with both CLIENT and SERVER targets");
  }
  const base = await realpath(temporaryBase);
  const relative = path.relative(repository, base);
  if (!relative || (!relative.startsWith(".." + path.sep) && relative !== ".." && !path.isAbsolute(relative))) {
    throw new Error("The validation environment must be outside the source workspace");
  }
  const sourceVersion = version.officialSourceVersion ?? version.id;
  if (!/^[A-Za-z0-9][A-Za-z0-9._-]*$/u.test(sourceVersion)) {
    throw new Error("Exact source version is not a safe metadata filename");
  }
  const upstream = JSON.parse((await officialBytes(
    "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json", fetcher)).toString("utf8"));
  const descriptor = upstream.versions.find(entry => entry.id === sourceVersion);
  if (!descriptor || descriptor.type !== (version.releaseOnly ? "release" : "snapshot")
      || !/^[0-9a-f]{40}$/u.test(descriptor.sha1)) {
    throw new Error("Official metadata does not identify the configured exact source");
  }
  const metadata = await officialBytes(descriptor.url, fetcher);
  if (createHash("sha1").update(metadata).digest("hex") !== descriptor.sha1) {
    throw new Error("Official version metadata SHA-1 mismatch");
  }
  const parsedMetadata = JSON.parse(metadata.toString("utf8"));
  if (parsedMetadata.id !== sourceVersion || parsedMetadata.type !== descriptor.type) {
    throw new Error("Official version metadata identity mismatch");
  }
  const root = await mkdtemp(path.join(base, "sculk-validation-"));
  const minecraft = path.join(root, "minecraft");
  const server = path.join(root, "server");
  await mkdir(minecraft); await mkdir(server);
  const versionDirectory = path.join(minecraft, "versions", sourceVersion);
  await mkdir(versionDirectory, { recursive: true });
  await writeFile(path.join(versionDirectory, sourceVersion + ".json"), metadata, { flag: "wx" });
  const preview = !version.releaseOnly;
  const installationArguments = ["--install-all", "--version", version.id,
    ...(preview ? ["--experimental"] : []), "--reinstall",
    "--minecraft-dir", minecraft, "--server-dir", server];
  const gradleArguments = installationArguments.map(value => /\s/u.test(value) ? '"' + value + '"' : value).join(" ");
  const command = ["--console=plain", "--dependency-verification=strict", ":installer:run", "--args=" + gradleArguments];
  const manifest = {
    schemaVersion: 1, kind: "sculk-isolated-validation", repository, version: version.id,
    officialSourceVersion: sourceVersion,
    metadata: { url: descriptor.url, sha1: descriptor.sha1 },
    root, minecraftDirectory: minecraft, serverDirectory: server,
    installationArguments, gradleArguments: command
  };
  await writeFile(path.join(root, "workspace.json"), JSON.stringify(manifest, null, 2) + "\n", { flag: "wx" });
  const instructions = `# Isolated Sculk validation

This workspace selects ${version.id} from exact source ${manifest.officialSourceVersion}. Its official launcher version JSON is present and SHA-1 verified.

Use JDK 26 for Gradle, Node.js 22+ for tooling, Java 25 for the game and a licensed Minecraft account for graphical CLIENT validation. Installation requires network access and a complete assets.sculk. Close Minecraft and the launcher before installation. Review Minecraft's EULA separately for this disposable SERVER.

## Install CLIENT and SERVER

PowerShell:

~~~powershell
Set-Location -LiteralPath ${ps(repository)}
& ${ps(path.join(repository, "gradlew.bat"))} ${command.map(ps).join(" ")}
~~~

POSIX:

~~~sh
cd ${sh(repository)}
${sh(path.join(repository, "gradlew"))} ${command.map(sh).join(" ")}
~~~

Open the official launcher with its working directory configured as ${minecraft}, sign in through its interface and select the installed Sculk profile. Use only disposable worlds in that directory. The SERVER destination is ${server}. The generated commands supply both isolated destinations explicitly.

## Actual observations

Check CLIENT startup, pack compatibility, text/background layout, a new world, save and reopen, integrated-server shutdown, LAN with another licensed test client, and the graphics settings claimed for release. Start and stop the dedicated SERVER and verify its disposable world reopens. Repeat reinstall and repair only in this workspace.

Capture the actual Java 25 identity using captureSmokeRuntime before and after execution. Follow docs/internal/RUNTIME-SMOKE-TESTS.md for source/artifact binding and the complete platform matrix. Write failures and missing execution honestly. workspace.json describes paths and commands and grants no smoke-test pass.

This workspace is intentionally outside the repository. After validation, retain any wanted observations, stop its processes, verify the workspace.json marker and remove only this workspace root: ${root}.
`;
  await writeFile(path.join(root, "README.md"), instructions, { flag: "wx" });
  return manifest;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const result = await prepareEnvironment(process.argv[2], process.argv[3]);
  console.log(JSON.stringify(result, null, 2));
}
