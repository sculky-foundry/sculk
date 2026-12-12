import { readFile } from "node:fs/promises";
import { resolve } from "node:path";
import { parseJsonStrict } from "./network.mjs";

export const POLICY_PATH = "manifests/release-radar-policy.json";

function requireObject(value, name) {
  if (!value || typeof value !== "object" || Array.isArray(value)) {
    throw new Error(`Release Radar policy ${name} must be an object`);
  }
  return value;
}

export async function loadPolicy(workspace) {
  const path = resolve(workspace, POLICY_PATH);
  const policy = parseJsonStrict(await readFile(path, "utf8"));
  requireObject(policy, "root");
  if (policy.schemaVersion !== 1) {
    throw new Error(`Unsupported Release Radar policy schemaVersion: ${policy.schemaVersion}`);
  }
  if (policy.product !== "Sculk") {
    throw new Error(`Release Radar policy product must be Sculk, found ${policy.product}`);
  }
  requireObject(policy.network, "network");
  requireObject(policy.toolchain, "toolchain");
  requireObject(policy.dependencies, "dependencies");
  requireObject(policy.github, "github");
  requireObject(policy.minecraft, "minecraft");
  requireObject(policy.impact, "impact");
  requireObject(policy.apply, "apply");
  if (!Array.isArray(policy.network.allowedOrigins) || policy.network.allowedOrigins.length === 0) {
    throw new Error("Release Radar policy network.allowedOrigins must be non-empty");
  }
  const origins = new Set();
  for (const origin of policy.network.allowedOrigins) {
    const parsed = new URL(origin);
    if (parsed.protocol !== "https:" || parsed.origin !== origin || origins.has(origin)) {
      throw new Error(`Invalid or duplicate Release Radar allowed origin: ${origin}`);
    }
    origins.add(origin);
  }
  const precedence = policy.minecraft.preview?.sameLineStagePrecedence;
  if (JSON.stringify(precedence) !== JSON.stringify({ SNAPSHOT: 1, PRE_RELEASE: 2, RELEASE_CANDIDATE: 3 })) {
    throw new Error("Release Radar preview precedence must be SNAPSHOT < PRE_RELEASE < RELEASE_CANDIDATE");
  }
  if (!Array.isArray(policy.apply.allowedFiles) || policy.apply.allowedFiles.length === 0) {
    throw new Error("Release Radar policy apply.allowedFiles must be non-empty");
  }
  return Object.freeze(policy);
}
