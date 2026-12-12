#!/usr/bin/env node

import { spawn } from "node:child_process";
import process from "node:process";
import { pathToFileURL } from "node:url";
export const RELEASE_REPOSITORY = "sculk-dot-io/sculk";

const ACTIONS = new Map([
  ["release-create", "create"],
  ["release-download", "download"],
  ["release-edit", "edit"],
  ["release-upload", "upload"],
  ["release-view", "view"]
]);

export function releaseArguments(argv) {
  const [command, ...args] = argv;
  const action = ACTIONS.get(command);
  if (!action) {
    throw new Error(`Unknown release command: ${command ?? ""}`);
  }
  if (args.length === 0) {
    throw new Error(`${command} requires GitHub CLI release arguments.`);
  }

  const repositoryIndexes = args
    .map((value, index) => value === "--repo" || value === "-R" ? index : -1)
    .filter(index => index >= 0);
  if (repositoryIndexes.length !== 1) {
    throw new Error(`${command} requires exactly one --repo ${RELEASE_REPOSITORY}.`);
  }
  const repository = args[repositoryIndexes[0] + 1];
  if (repository !== RELEASE_REPOSITORY) {
    throw new Error(`Release operations are restricted to ${RELEASE_REPOSITORY}.`);
  }
  return ["release", action, ...args];
}

export function runProcess({ executable, args, cwd = process.cwd() }) {
  return new Promise((resolve, reject) => {
    const child = spawn(executable, args, {
      cwd,
      env: process.env,
      stdio: "inherit",
      windowsHide: true
    });
    child.once("error", reject);
    child.once("exit", (code, signal) => {
      if (signal) {
        reject(new Error(`${executable} terminated by ${signal}.`));
      } else {
        resolve(code ?? 1);
      }
    });
  });
}

function usage() {
  return "Usage: node scripts/github-release.mjs release-<view|create|download|edit|upload> <gh release arguments>\n";
}

export async function main(argv = process.argv.slice(2), dependencies = {}) {
  if (argv.length === 0 || argv[0] === "--help" || argv[0] === "help") {
    process.stdout.write(usage());
    return 0;
  }
  const runner = dependencies.runner ?? runProcess;
  const exitCode = await runner({
    executable: dependencies.executable ?? "gh",
    args: releaseArguments(argv),
    cwd: dependencies.cwd ?? process.cwd()
  });
  if (exitCode !== 0) {
    throw new Error(`GitHub CLI release operation failed with exit code ${exitCode}.`);
  }
  return exitCode;
}

const isCLI = process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url;
if (isCLI) {
  main().catch(failure => {
    process.stderr.write(`${failure.message}\n`);
    process.exitCode = 1;
  });
}
