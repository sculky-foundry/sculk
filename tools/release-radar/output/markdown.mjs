import { writeFile } from "node:fs/promises";
import { jsonOutputInternals } from "./json.mjs";

function cell(value) {
  if (value === null || value === undefined || value === "") return "—";
  return String(value).replaceAll("|", "\\|").replaceAll("\n", " ");
}

export function renderMarkdown(report) {
  const lines = [
    "# Sculk Release Radar",
    "",
    `- Mode: \`${report.mode}\``,
    `- Scope: \`${report.scope}\``,
    `- Observed: \`${report.observedAt}\``,
    `- Applied files: ${report.apply.changedFiles.length}`,
    "",
    "| Component | Category | Current | Latest allowed | Latest upstream | Lifecycle | Status | Apply |",
    "| --- | --- | --- | --- | --- | --- | --- | --- |"
  ];
  for (const result of report.results) {
    lines.push(`| ${cell(result.component)} | ${cell(result.category)} | ${cell(result.current)} | ${cell(result.latestAllowed)} | ${cell(result.latestUpstream)} | ${cell(result.lifecycle)} | ${cell(result.status)} | ${result.applyPermitted ? "yes" : "no"} |`);
  }
  lines.push("", "## Summary", "", "```json", JSON.stringify(report.summary, null, 2), "```");
  if (report.minecraft) {
    lines.push("", "## Minecraft", "", "```json", JSON.stringify(report.minecraft, null, 2), "```");
  }
  if (report.apply.changedFiles.length > 0) {
    lines.push("", "## Controlled mutation", "", ...report.apply.changedFiles.map(path => `- \`${path}\``));
  }
  return lines.join("\n") + "\n";
}

export async function writeMarkdownReport(workspace, path, report) {
  const absolute = await jsonOutputInternals.prepareBuildReport(workspace, path);
  await writeFile(absolute, renderMarkdown(report), "utf8");
  return absolute;
}
