package io.sculk.patcher.verify;

import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.io.SHA256Hasher;
import io.sculk.patcher.io.WorkspacePathValidator;
import io.sculk.patcher.json.JSONParser;
import io.sculk.patcher.json.JSONValue;
import io.sculk.patcher.launcher.SculkLauncherVersionIDs;
import io.sculk.patcher.manifest.SupportedVersion;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class InstalledClientRuntimeVerifier {
    private static final String JVM_VERIFICATION_ENTRY = "META-INF/sculk/jvm-verification.properties";

    private final WorkspacePathValidator pathValidator;
    private final SHA256Hasher sha256Hasher;

    InstalledClientRuntimeVerifier(
        final WorkspacePathValidator pathValidator,
        final SHA256Hasher sha256Hasher
    ) {
        this.pathValidator = pathValidator;
        this.sha256Hasher = sha256Hasher;
    }

    List<VerificationFinding> verify(
        final Path workspace,
        final Path minecraftDirectory,
        final String version,
        final String sourceVersion,
        final List<SupportedVersion.ComponentPatchSet> components
    ) {
        List<VerificationFinding> findings = new ArrayList<>();
        String versionId = SculkLauncherVersionIDs.versionId(version, sourceVersion);
        Path versionDirectory = this.pathValidator.resolveInside(
            minecraftDirectory.toAbsolutePath().normalize(),
            Path.of("versions", versionId)
        );
        Path jar = this.pathValidator.resolveInside(
            versionDirectory,
            Path.of(versionId + ".jar")
        );
        Path versionJson = this.pathValidator.resolveInside(
            versionDirectory,
            Path.of(versionId + ".json")
        );

        if (!Files.isRegularFile(jar)) {
            findings.add(fail("installed-runtime", "installed Sculk client jar is missing", jar.toString(), "missing"));
            return List.copyOf(findings);
        }

        String actualHash;
        try {
            actualHash = this.sha256Hasher.sha256(jar);
        } catch (RuntimeException exception) {
            findings.add(fail("installed-runtime", "installed Sculk client jar is unreadable", "readable jar", exception.getMessage()));
            return List.copyOf(findings);
        }

        this.verifyVersionJson(versionJson, versionId, sourceVersion, actualHash, findings);
        this.verifyJarMetadata(workspace, jar, actualHash, components, findings);
        return List.copyOf(findings);
    }

    private void verifyVersionJson(
        final Path path,
        final String versionId,
        final String sourceVersion,
        final String actualHash,
        final List<VerificationFinding> findings
    ) {
        if (!Files.isRegularFile(path)) {
            findings.add(fail("launcher-version-json", "installed Sculk version JSON is missing", path.toString(), "missing"));
            return;
        }
        try {
            JSONValue.JSONObject value = JSONParser.parse(Files.readString(path)).asObject();
            JSONValue.JSONObject sculk = value.requiredObject("sculk");
            if (!versionId.equals(value.requiredString("id"))
                || !versionId.equals(value.requiredString("jar"))
                || !sourceVersion.equals(value.requiredString("inheritsFrom"))
                || !"client".equals(sculk.requiredString("target"))
                || !actualHash.equals(sculk.requiredString("sha256"))) {
                findings.add(fail(
                    "launcher-version-json",
                    "installed Sculk version JSON does not bind the exact client jar",
                    versionId + "/" + actualHash,
                    "identity or hash mismatch"
                ));
                return;
            }
            findings.add(pass(
                "launcher-version-json",
                "installed Sculk version JSON binds the exact client jar",
                actualHash,
                actualHash
            ));
        } catch (IOException | RuntimeException exception) {
            findings.add(fail(
                "launcher-version-json",
                "installed Sculk version JSON is invalid",
                "valid Sculk JSON",
                exception.getMessage()
            ));
        }
    }

    private void verifyJarMetadata(
        final Path workspace,
        final Path jar,
        final String actualHash,
        final List<SupportedVersion.ComponentPatchSet> components,
        final List<VerificationFinding> findings
    ) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (SupportedVersion.ComponentPatchSet component : components) {
                String entryName = metadataEntry(component.component());
                ZipEntry entry = zip.getEntry(entryName);
                Path expectedPath = this.pathValidator.resolveInside(
                    workspace,
                    component.patchSet().resolve("runtime.properties")
                );
                if (entry == null || entry.isDirectory()) {
                    findings.add(fail(
                        "installed-runtime-metadata",
                        "installed client component metadata is missing",
                        entryName,
                        "missing"
                    ));
                    continue;
                }
                byte[] actual = zip.getInputStream(entry).readAllBytes();
                byte[] expected = Files.readAllBytes(expectedPath);
                if (!Arrays.equals(expected, actual)) {
                    findings.add(fail(
                        "installed-runtime-metadata",
                        "installed client component metadata differs from the exact patch contract",
                        component.component().id(),
                        "mismatch"
                    ));
                    continue;
                }
                findings.add(pass(
                    "installed-runtime-metadata",
                    "installed client component metadata matches the exact patch contract",
                    component.component().id(),
                    component.component().id()
                ));
            }

            ZipEntry verification = zip.getEntry(JVM_VERIFICATION_ENTRY);
            if (verification == null
                || verification.isDirectory()
                || zip.getInputStream(verification).readAllBytes().length == 0) {
                findings.add(fail(
                    "installed-runtime-jvm-verification",
                    "installed client lacks assembled JVM verification evidence",
                    JVM_VERIFICATION_ENTRY,
                    "missing or empty"
                ));
            } else {
                findings.add(pass(
                    "installed-runtime-jvm-verification",
                    "installed client contains assembled JVM verification evidence",
                    JVM_VERIFICATION_ENTRY,
                    "present"
                ));
            }
            findings.add(pass(
                "installed-runtime",
                "installed Sculk client jar hash matches its launcher version contract",
                actualHash,
                actualHash
            ));
        } catch (IOException | RuntimeException exception) {
            findings.add(fail(
                "installed-runtime",
                "installed Sculk client jar is invalid",
                "readable verified jar",
                exception.getMessage()
            ));
        }
    }

    private static String metadataEntry(final RuntimeComponent component) {
        return switch (component) {
            case CLIENT_FRONTEND -> "META-INF/sculk/runtime.properties";
            case INTEGRATED_LOGICAL_SERVER -> "META-INF/sculk/integrated-logical-server-runtime.properties";
            case DEDICATED_LOGICAL_SERVER -> throw new IllegalArgumentException(
                "Dedicated server metadata cannot be verified as an installed client component"
            );
        };
    }

    private static VerificationFinding pass(
        final String component,
        final String reason,
        final String expected,
        final String actual
    ) {
        return new VerificationFinding(VerificationSeverity.PASS, component, reason, expected, actual);
    }

    private static VerificationFinding fail(
        final String component,
        final String reason,
        final String expected,
        final String actual
    ) {
        return new VerificationFinding(VerificationSeverity.FAIL, component, reason, expected, actual);
    }
}
