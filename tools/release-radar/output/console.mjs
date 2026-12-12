export function renderConsole(report) {
  const lines = [
    `Sculk Release Radar | ${report.mode.toUpperCase()} | ${report.scope}`,
    `Observed ${report.observedAt}`
  ];
  for (const result of report.results) {
    lines.push(`${result.status.padEnd(28)} ${result.component}: ${result.current ?? "unknown"} -> allowed ${result.latestAllowed ?? "unknown"} (upstream ${result.latestUpstream ?? "unknown"})`);
    if (result.blockerReason) lines.push(`  blocked: ${result.blockerReason}`);
    if (result.reviewReason) lines.push(`  review: ${result.reviewReason}`);
  }
  lines.push(`Summary ${Object.entries(report.summary).map(([key, value]) => `${key}=${value}`).join(" ")}`);
  if (report.apply.blocked) {
    lines.push(`APPLY BLOCKED: ${report.apply.blockerReason}`);
  } else if (report.mode === "apply") {
    lines.push(`Applied ${report.apply.changedFiles.length} tracked file(s): ${report.apply.changedFiles.join(", ") || "none"}`);
  } else {
    lines.push(`Dry run planned ${report.apply.changedFiles.length} tracked file(s); tracked source was not modified.`);
  }
  return lines.join("\n");
}
