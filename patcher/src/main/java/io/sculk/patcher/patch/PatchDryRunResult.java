package io.sculk.patcher.patch;

import io.sculk.patcher.RuntimeComponent;
import io.sculk.patcher.RuntimeSide;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.adapter.ExactMinecraftAdapterIdentity;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

public record PatchDryRunResult(String version, List<SidePlan> sidePlans) {
    public PatchDryRunResult {
        sidePlans = List.copyOf(sidePlans.stream()
            .sorted(Comparator.comparing((SidePlan plan) -> plan.target().id()).thenComparing(plan -> plan.component().id()))
            .toList());
    }

    public String describe() {
        StringBuilder builder = new StringBuilder();
        builder.append("Sculk patch dry run").append(System.lineSeparator());
        builder.append("version=").append(this.version).append(System.lineSeparator());
        for (SidePlan plan : this.sidePlans) {
            builder.append(System.lineSeparator());
            builder.append("target=").append(plan.target().id()).append(System.lineSeparator());
            builder.append("component=").append(plan.component().id()).append(System.lineSeparator());
            builder.append("mojangSide=").append(plan.mojangSide().id()).append(System.lineSeparator());
            builder.append("officialJar=").append(plan.officialJar()).append(System.lineSeparator());
            builder.append("officialJarSha1=").append(plan.officialJarSha1()).append(System.lineSeparator());
            builder.append("officialJarSha256=").append(plan.officialJarSHA256()).append(System.lineSeparator());
            builder.append("expectedOfficialJarSize=").append(plan.expectedOfficialJarSize()).append(System.lineSeparator());
            builder.append("patchSet=").append(plan.patchSetDirectory()).append(System.lineSeparator());
            builder.append("patchSetId=").append(plan.patchSetId()).append(System.lineSeparator());
            plan.exactAdapterIdentity().ifPresent(identity -> builder.append("exactAdapter=")
                .append(identity.canonicalKey()).append(System.lineSeparator()));
            plan.exactAdapterFingerprintSha256().ifPresent(fingerprint -> builder
                .append("exactAdapterFingerprintSha256=").append(fingerprint).append(System.lineSeparator()));
            builder.append("patchSetSha256=").append(plan.patchSetSHA256()).append(System.lineSeparator());
            builder.append("overlaySourceSha256=").append(plan.overlaySourceSHA256()).append(System.lineSeparator());
            builder.append("steps=").append(plan.steps().size()).append(System.lineSeparator());
            for (int i = 0; i < plan.steps().size(); i++) {
                PatchStep step = plan.steps().get(i);
                builder.append("  ")
                    .append(i + 1)
                    .append(". ")
                    .append(step.id())
                    .append(" [")
                    .append(step.type().id())
                    .append("]")
                    .append(" origin=")
                    .append(step.origin());
                step.containerJar().ifPresent(container -> builder.append(" in ").append(container));
                if (step instanceof PatchStep.CopyOwnedFile copyOwnedFile) {
                    builder.append(" ")
                        .append(copyOwnedFile.sourceDescription())
                        .append(" -> ")
                        .append(copyOwnedFile.target());
                    if (copyOwnedFile.optionalSource()) {
                        builder.append(" optionalSource=true");
                    }
                } else if (step instanceof PatchStep.CopyOwnedClass copyOwnedClass) {
                    builder.append(" ")
                        .append(copyOwnedClass.source())
                        .append(" -> ")
                        .append(copyOwnedClass.target());
                } else if (step instanceof PatchStep.BytecodeHook bytecodeHook) {
                    builder.append(" ")
                        .append(bytecodeHook.targetClass())
                        .append("#")
                        .append(bytecodeHook.methodName())
                        .append(bytecodeHook.methodDescriptor())
                        .append(" -> ")
                        .append(bytecodeHook.hookClass())
                        .append(".")
                        .append(bytecodeHook.hookMethodName())
                        .append(bytecodeHook.hookMethodDescriptor());
                } else if (step instanceof PatchStep.BytecodeHookBeforeMethodCall bytecodeHook) {
                    builder.append(" ")
                        .append(bytecodeHook.targetClass())
                        .append("#")
                        .append(bytecodeHook.methodName())
                        .append(bytecodeHook.methodDescriptor())
                        .append(" before ")
                        .append(bytecodeHook.expectedInvokeOwner())
                        .append(".")
                        .append(bytecodeHook.expectedInvokeName())
                        .append(bytecodeHook.expectedInvokeDescriptor())
                        .append(" at offset ")
                        .append(bytecodeHook.expectedInvokeOffset())
                        .append(" -> ")
                        .append(bytecodeHook.hookClass())
                        .append(".")
                        .append(bytecodeHook.hookMethodName())
                        .append(bytecodeHook.hookMethodDescriptor());
                } else if (step instanceof PatchStep.BytecodeReplaceExactPlayerChunkSelection replaceSelection) {
                    builder.append(" ")
                        .append(replaceSelection.targetClass())
                        .append("#")
                        .append(replaceSelection.methodName())
                        .append(replaceSelection.methodDescriptor())
                        .append(" classSha256=")
                        .append(replaceSelection.expectedClassSha256())
                        .append(" -> ")
                        .append(replaceSelection.replacementStaticOwner())
                        .append(".")
                        .append(replaceSelection.replacementStaticName())
                        .append(replaceSelection.replacementStaticDescriptor());
                } else if (step instanceof PatchStep.ReplaceExactStringConstant replaceString) {
                    builder.append(" ")
                        .append(replaceString.targetClass())
                        .append("#")
                        .append(replaceString.methodName())
                        .append(replaceString.methodDescriptor())
                        .append(" replace \"")
                        .append(replaceString.expectedValue())
                        .append("\" -> \"")
                        .append(replaceString.replacementValue())
                        .append("\"");
                }
                if (!step.description().isBlank()) {
                    builder.append(" - ").append(step.description());
                }
                builder.append(System.lineSeparator());
            }
        }

        return builder.toString();
    }

    public record SidePlan(
        RuntimeTarget target,
        RuntimeComponent component,
        RuntimeSide mojangSide,
        String officialSourceVersion,
        Path officialJar,
        String officialJarSha1,
        String officialJarSHA256,
        Path patchSetDirectory,
        String patchSetId,
        String patchSetSHA256,
        String overlaySourceSHA256,
        long expectedOfficialJarSize,
        List<PatchStep> steps,
        Optional<ExactMinecraftAdapterIdentity> exactAdapterIdentity,
        Optional<String> exactAdapterFingerprintSha256
    ) {
        public SidePlan {
            if (!officialJarSHA256.matches("[0-9a-f]{64}")
                || !patchSetSHA256.matches("[0-9a-f]{64}")
                || !overlaySourceSHA256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid patch-plan content identity");
            }
            if (officialSourceVersion == null || officialSourceVersion.isBlank()) {
                throw new IllegalArgumentException("Invalid official source version");
            }
            steps = List.copyOf(steps);
            exactAdapterIdentity = exactAdapterIdentity == null ? Optional.empty() : exactAdapterIdentity;
            exactAdapterFingerprintSha256 = exactAdapterFingerprintSha256 == null
                ? Optional.empty()
                : exactAdapterFingerprintSha256.map(String::toLowerCase);
            exactAdapterFingerprintSha256.ifPresent(value -> {
                if (!value.matches("[0-9a-f]{64}")) {
                    throw new IllegalArgumentException("Invalid exact-adapter fingerprint identity");
                }
            });
            if (exactAdapterIdentity.isPresent() != exactAdapterFingerprintSha256.isPresent()) {
                throw new IllegalArgumentException(
                    "Exact-adapter identity and fingerprint must either both be present or both be absent"
                );
            }
        }

        public SidePlan(
            final RuntimeTarget target,
            final RuntimeComponent component,
            final RuntimeSide mojangSide,
            final String officialSourceVersion,
            final Path officialJar,
            final String officialJarSha1,
            final String officialJarSHA256,
            final Path patchSetDirectory,
            final String patchSetId,
            final String patchSetSHA256,
            final String overlaySourceSHA256,
            final long expectedOfficialJarSize,
            final List<PatchStep> steps
        ) {
            this(
                target,
                component,
                mojangSide,
                officialSourceVersion,
                officialJar,
                officialJarSha1,
                officialJarSHA256,
                patchSetDirectory,
                patchSetId,
                patchSetSHA256,
                overlaySourceSHA256,
                expectedOfficialJarSize,
                steps,
                Optional.empty(),
                Optional.empty()
            );
        }
    }
}
