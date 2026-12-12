import assert from "node:assert/strict";
import test from "node:test";
import {
  RELEASE_REPOSITORY,
  main,
  releaseArguments
} from "../../scripts/github-release.mjs";

test("release wrapper maps only the supported GitHub release actions", () => {
  assert.deepEqual(
    releaseArguments(["release-download", "1.0.0", "--repo", RELEASE_REPOSITORY, "--pattern", "*"]),
    ["release", "download", "1.0.0", "--repo", RELEASE_REPOSITORY, "--pattern", "*"]
  );
  assert.throws(
    () => releaseArguments(["release-delete", "1.0.0", "--repo", RELEASE_REPOSITORY]),
    /Unknown release command/u
  );
});

test("release wrapper rejects missing, duplicate, and foreign repository selection", () => {
  assert.throws(
    () => releaseArguments(["release-view", "1.0.0"]),
    /requires exactly one/u
  );
  assert.throws(
    () => releaseArguments(["release-view", "--repo", "example/foreign"]),
    /restricted/u
  );
  assert.throws(
    () => releaseArguments([
      "release-view", "--repo", RELEASE_REPOSITORY, "--repo", RELEASE_REPOSITORY
    ]),
    /requires exactly one/u
  );
});

test("release wrapper invokes gh without configuring or inspecting a personal account", async () => {
  const calls = [];
  const result = await main(
    ["release-view", "--repo", RELEASE_REPOSITORY, "--json", "tagName"],
    {
      cwd: "C:/workspace",
      runner: async call => {
        calls.push(call);
        return 0;
      }
    }
  );
  assert.equal(result, 0);
  assert.deepEqual(calls, [{
    executable: "gh",
    args: ["release", "view", "--repo", RELEASE_REPOSITORY, "--json", "tagName"],
    cwd: "C:/workspace"
  }]);
});
