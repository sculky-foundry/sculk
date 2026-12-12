#!/usr/bin/env node

import { resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { runReleaseRadar } from "./engine.mjs";
import { renderConsole } from "./output/console.mjs";
import { writeJsonReport } from "./output/json.mjs";
import { writeMarkdownReport } from "./output/markdown.mjs";

function parseArguments(argv) {
  const options = {
    workspace: process.cwd(),
    scope: "all",
    mode: "dry-run",
    jsonReport: "build/reports/sculk/release-radar.json",
    markdownReport: "build/reports/sculk/release-radar.md"
  };
  for (let index = 0; index < argv.length; index += 1) {
    const argument = argv[index];
    const value = argv[index + 1];
    if (!["--workspace", "--scope", "--mode", "--json-report", "--markdown-report"].includes(argument) || value === undefined) {
      throw new Error(`Unknown or incomplete Release Radar argument: ${argument}`);
    }
    index += 1;
    if (argument === "--workspace") options.workspace = resolve(value);
    if (argument === "--scope") options.scope = value;
    if (argument === "--mode") options.mode = value;
    if (argument === "--json-report") options.jsonReport = value;
    if (argument === "--markdown-report") options.markdownReport = value;
  }
  if (!["dry-run", "apply"].includes(options.mode)) {
    throw new Error("Release Radar mode must be 'dry-run' or 'apply'");
  }
  return options;
}

async function main() {
  const options = parseArguments(process.argv.slice(2));
  const report = await runReleaseRadar(options);
  await Promise.all([
    writeJsonReport(options.workspace, options.jsonReport, report),
    writeMarkdownReport(options.workspace, options.markdownReport, report)
  ]);
  process.stdout.write(renderConsole(report) + "\n");
  if (report.apply.blocked) process.exitCode = 2;
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  main().catch(error => {
    process.stderr.write(`Sculk Release Radar failed: ${error.stack ?? error.message}\n`);
    process.exitCode = 1;
  });
}

export const cliInternals = Object.freeze({ parseArguments });
