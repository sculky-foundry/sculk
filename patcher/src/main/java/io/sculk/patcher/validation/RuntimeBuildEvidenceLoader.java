package io.sculk.patcher.validation;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.SculkBuildVersion;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class RuntimeBuildEvidenceLoader {
    private static final long MAX_REPORT_BYTES = 1024L * 1024L;
    private static final Set<String> IDENTITY_FIELDS = Set.of(
        "sculkVersion",
        "version",
        "officialSourceVersion",
        "target",
        "officialJarSha256",
        "outputJarSha256",
        "sourceCommitSha",
        "workingTreeState",
        "canonicalSourceSha256",
        "javaVendor",
        "javaVersion",
        "patchSetSha256",
        "overlaySourceSha256",
        "automatedVerification",
        "manualSmoke",
        "validationIdentitySha256"
    );

    public RuntimeBuildEvidence load(final Path report) {
        try {
            if (!Files.isRegularFile(report, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(report)
                || Files.size(report) > MAX_REPORT_BYTES) {
                throw new PatcherException("Runtime build evidence is missing, linked, or oversized");
            }
            List<String> lines = Files.readAllLines(report, StandardCharsets.UTF_8);
            if (lines.isEmpty() || !(lines.getFirst().equals("Sculk local runtime build report")
                || lines.getFirst().equals("Sculk client runtime build report"))) {
                throw new PatcherException("Runtime build evidence has an invalid header");
            }
            Map<String, String> fields = new LinkedHashMap<>();
            for (String line : lines.subList(1, lines.size())) {
                for (String field : IDENTITY_FIELDS) {
                    String prefix = field + "=";
                    if (!line.startsWith(prefix)) {
                        continue;
                    }
                    if (fields.put(field, line.substring(prefix.length())) != null) {
                        throw new PatcherException(
                            "Runtime build evidence repeats identity field " + field
                        );
                    }
                }
            }
            if (!fields.keySet().equals(IDENTITY_FIELDS)) {
                throw new PatcherException("Runtime build evidence identity fields are incomplete");
            }
            if (!SculkBuildVersion.current().equals(fields.get("sculkVersion"))) {
                throw new PatcherException("Runtime build evidence is for another Sculk version");
            }

            Optional<String> commit = "unavailable".equals(fields.get("sourceCommitSha"))
                ? Optional.empty()
                : Optional.of(fields.get("sourceCommitSha"));
            SourceTreeIdentity.WorkingTreeState treeState = java.util.Arrays.stream(
                SourceTreeIdentity.WorkingTreeState.values()
            ).filter(candidate -> candidate.id().equals(fields.get("workingTreeState")))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Invalid build-evidence tree state"));
            ValidationIdentity identity = new ValidationIdentity(
                new SourceTreeIdentity(commit, treeState, fields.get("canonicalSourceSha256")),
                fields.get("version"),
                fields.get("officialSourceVersion"),
                fields.get("officialJarSha256"),
                fields.get("patchSetSha256"),
                fields.get("overlaySourceSha256"),
                RuntimeTarget.parse(fields.get("target")),
                fields.get("javaVendor"),
                fields.get("javaVersion"),
                fields.get("outputJarSha256"),
                ValidationIdentity.AutomatedVerificationResult.parse(
                    fields.get("automatedVerification")
                ),
                ValidationIdentity.ManualSmokeResult.parse(fields.get("manualSmoke"))
            );
            if (identity.automatedVerification()
                    != ValidationIdentity.AutomatedVerificationResult.PASSED
                || identity.manualSmoke() != ValidationIdentity.ManualSmokeResult.NOT_RUN
                || !identity.identitySHA256().equals(fields.get("validationIdentitySha256"))) {
                throw new PatcherException(
                    "Runtime build evidence identity does not match its verification content"
                );
            }
            return new RuntimeBuildEvidence(identity, fields.get("validationIdentitySha256"));
        } catch (IOException exception) {
            throw new PatcherException("Failed to read runtime build evidence", exception);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            throw new PatcherException("Invalid runtime build evidence", exception);
        }
    }

    public record RuntimeBuildEvidence(
        ValidationIdentity identity,
        String evidenceIdentitySHA256
    ) {
    }
}
