import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtemp, mkdir, writeFile, rm } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import {
  assertCommitMessage, assertPublishablePath, verifyIndexPublicationBoundary, verifyPublicationHistory
} from "../../scripts/git-workflow.mjs";

test("plain commit titles start with a capitalised verb and omit the final full stop", () => {
  for (const title of [
    "Release batch permits before returning results",
    "Resolve test paths and retry transient Gradle downloads",
    "Use capitalised imperative commit titles",
    "Fix " + "x".repeat(68)
  ]) {
    assert.equal(assertCommitMessage(title), title);
    assert.equal(assertCommitMessage(title + "\r\n\r\nExplain the change.\r\n"), title);
  }
  for (const message of [
    "release batch permits", "RELEASE batch permits", "Release", "Release batch permits.",
    "Release batch permits ", "Release batch permits\nBody", "Update files", "Fix bugs",
    "Fix " + "x".repeat(69), "Fix(unknown): preserve outputs"
  ]) {
    assert.throws(() => assertCommitMessage(message), { code: "SCULK_GIT_POLICY" }, message);
  }
});

test("scoped commit messages still explain breaking behaviour", () => {
  for (const message of ["fix(installer): preserve retained runtime outputs", "feat(installer)!: change server destinations\n\nBREAKING CHANGE: servers now use the user directory"]) {
    assert.equal(assertCommitMessage(message), message.split("\n")[0]);
  }
  for (const message of ["update files", "fix(unknown): update files", "fix(installer): update files", "fix(installer): preserve outputs.", "fix(installer): preserve outputs ", "fix(installer): preserve outputs\nbody", "feat(installer)!: change destinations", "docs(docs): " + "x".repeat(80)]) {
    assert.throws(() => assertCommitMessage(message));
  }
});

test("only root .github is a public dot directory and private inputs fail closed", () => {
  for (const name of [".github/workflows/ci.yml", ".gitignore", "assets.sculk", "gradle/wrapper/gradle-wrapper.jar", "patches/client/26.3/.gitkeep", "patcher/src/test/java/net/minecraft/world/level/ChunkPos.java"]) {
    assert.equal(assertPublishablePath(name), name);
  }
  for (const name of [".agents/skills/test/SKILL.md", "docs/.notes/report.md", ".github/.notes/report.md", "docs/.github/report.md", "build/result.json", "world/level.dat", "assets/brand/logo.svg", "AGENTS.md", "docs/CODEX-HANDOFF.md", "client.jar", "client.JAR", "patches/client/26.3/resource-pack/a.png", "patches/client/26.3/font/MinecraftFive-Regular.ttf", "../file", "a\\b", "key.pem", ".env.local", "nested/.env.production", "nested/APP.IML", "Sculk.ipr", "Sculk.iws"]) {
    assert.throws(() => assertPublishablePath(name));
  }
});

test("private inputs stay private when file or directory casing changes", () => {
  for (const name of ["docs/agents.md", "docs/Codex-Handoff.MD", "docs/Build/file.txt", "Assets/icon.svg",
    "patches/client/26.1/font/minecraftfive-regular.ttf", "patches/client/26.1/Resource-Pack/pack.png"]) {
    assert.throws(() => assertPublishablePath(name), { code: "SCULK_GIT_POLICY" }, name);
  }
});

test("index and outgoing history reject private files even when later deleted", async () => {
  const root = await mkdtemp(path.join(os.tmpdir(), "sculk-publication-fixture-"));
  const git = (...args) => execFileSync("git", ["-c", `safe.directory=${root.replaceAll("\\", "/")}`,
    "-c", "commit.gpgsign=false", "-c", "core.autocrlf=false", ...args], {
    cwd: root, encoding: "utf8", env: { ...process.env,
      GIT_CONFIG_NOSYSTEM: "1", GIT_CONFIG_GLOBAL: process.platform === "win32" ? "NUL" : "/dev/null",
      GIT_AUTHOR_NAME: "Fixture", GIT_AUTHOR_EMAIL: "fixture@example.invalid",
      GIT_COMMITTER_NAME: "Fixture", GIT_COMMITTER_EMAIL: "fixture@example.invalid" }
  });
  try {
    git("init", "--quiet");
    await writeFile(path.join(root, "source.txt"), "owned source\n");
    git("add", "--", "source.txt");
    git("commit", "--quiet", "-m", "feat(runtime): add fixture source");
    const base = git("rev-parse", "HEAD").trim();
    assert.equal(verifyIndexPublicationBoundary(root), 1);
    assert.equal(verifyPublicationHistory(root).reviewedCommits, 1);
    await mkdir(path.join(root, ".private"));
    await writeFile(path.join(root, ".private", "report.md"), "synthetic local report\n");
    git("add", "--", ".private/report.md");
    assert.throws(() => verifyIndexPublicationBoundary(root));
    git("commit", "--quiet", "-m", "test(policy): add private fixture");
    git("rm", "--quiet", "--", ".private/report.md");
    git("commit", "--quiet", "-m", "test(policy): remove private fixture");
    assert.equal(verifyIndexPublicationBoundary(root), 1);
    assert.throws(() => verifyPublicationHistory(root, base));
    for (const name of [".env.local", "nested/.env.production", "nested/project.iml", "Sculk.ipr", "Sculk.iws"]) {
      const previous = git("rev-parse", "HEAD").trim();
      await mkdir(path.dirname(path.join(root, name)), { recursive: true });
      await writeFile(path.join(root, name), "synthetic local configuration\n");
      git("add", "--", name);
      assert.throws(() => verifyIndexPublicationBoundary(root));
      git("commit", "--quiet", "-m", "test(policy): exercise private filename");
      git("rm", "--quiet", "--", name);
      git("commit", "--quiet", "-m", "test(policy): remove private filename");
      assert.equal(verifyIndexPublicationBoundary(root), 1);
      assert.throws(() => verifyPublicationHistory(root, previous));
    }

  } finally {
    await rm(root, { recursive: true, force: true });
  }
});
