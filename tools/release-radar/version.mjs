const SEMVER_PATTERN = /^(?:v)?(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:\.([0-9]+))?(?:[-.]?([0-9A-Za-z][0-9A-Za-z.-]*))?(?:\+([0-9A-Za-z][0-9A-Za-z.-]*))?$/;

export function parseVersion(value) {
  if (typeof value !== "string") {
    return null;
  }
  const match = SEMVER_PATTERN.exec(value.trim());
  if (!match) {
    return null;
  }
  return {
    raw: value,
    major: Number(match[1]),
    minor: Number(match[2] ?? 0),
    patch: Number(match[3] ?? 0),
    fourth: Number(match[4] ?? 0),
    prerelease: match[5] ?? null,
    build: match[6] ?? null
  };
}

function compareIdentifier(left, right) {
  const leftNumeric = /^\d+$/.test(left);
  const rightNumeric = /^\d+$/.test(right);
  if (leftNumeric && rightNumeric) {
    return Number(left) - Number(right);
  }
  if (leftNumeric !== rightNumeric) {
    return leftNumeric ? -1 : 1;
  }
  return left.localeCompare(right, "en");
}

function comparePrerelease(left, right) {
  if (left === right) {
    return 0;
  }
  if (left === null) {
    return 1;
  }
  if (right === null) {
    return -1;
  }
  const leftParts = left.split(/[.-]/);
  const rightParts = right.split(/[.-]/);
  const length = Math.max(leftParts.length, rightParts.length);
  for (let index = 0; index < length; index += 1) {
    if (leftParts[index] === undefined) {
      return -1;
    }
    if (rightParts[index] === undefined) {
      return 1;
    }
    const comparison = compareIdentifier(leftParts[index], rightParts[index]);
    if (comparison !== 0) {
      return comparison;
    }
  }
  return 0;
}

export function compareVersions(leftValue, rightValue) {
  const left = typeof leftValue === "string" ? parseVersion(leftValue) : leftValue;
  const right = typeof rightValue === "string" ? parseVersion(rightValue) : rightValue;
  if (!left || !right) {
    throw new Error(`Cannot compare non-version values: ${leftValue}, ${rightValue}`);
  }
  for (const field of ["major", "minor", "patch", "fourth"]) {
    if (left[field] !== right[field]) {
      return left[field] - right[field];
    }
  }
  const prerelease = comparePrerelease(left.prerelease, right.prerelease);
  if (prerelease !== 0) {
    return prerelease;
  }
  const leftBuild = left.build && /^\d+$/.test(left.build) ? Number(left.build) : 0;
  const rightBuild = right.build && /^\d+$/.test(right.build) ? Number(right.build) : 0;
  return leftBuild - rightBuild;
}

export function newestVersion(values) {
  return [...values].sort(compareVersions).at(-1) ?? null;
}

export function isPrerelease(value) {
  return parseVersion(value)?.prerelease !== null;
}

export function classifyUpdate(currentValue, candidateValue) {
  const current = parseVersion(currentValue);
  const candidate = parseVersion(candidateValue);
  if (!current || !candidate) {
    return "unknown";
  }
  if (candidate.major !== current.major) {
    return "major";
  }
  if (candidate.minor !== current.minor) {
    return "minor";
  }
  if (candidate.patch !== current.patch || candidate.fourth !== current.fourth || candidate.build !== current.build) {
    return "patch";
  }
  return "current";
}

export function normalizeNumericVersion(value) {
  return value.startsWith("v") ? value.slice(1) : value;
}
