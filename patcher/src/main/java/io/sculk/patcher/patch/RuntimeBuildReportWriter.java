package io.sculk.patcher.patch;

import io.sculk.patcher.PatcherException;
import io.sculk.patcher.RuntimeTarget;
import io.sculk.patcher.SculkBuildVersion;
import io.sculk.patcher.assets.ServerIconInstallPlan;
import io.sculk.patcher.validation.SourceTreeIdentity;
import io.sculk.patcher.validation.ValidationIdentity;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

final class RuntimeBuildReportWriter {
    private static final String CANONICAL_CLIENT_TARGET_ID = "client";

    private final JVMEnvironmentIdentity jvmEnvironment;

    RuntimeBuildReportWriter(final JVMEnvironmentIdentity jvmEnvironment) {
        this.jvmEnvironment = Objects.requireNonNull(jvmEnvironment, "jvmEnvironment");
    }

    String buildReport(
        final PatchDryRunRequest request,
        final PatchDryRunResult.SidePlan sidePlan,
        final Path outputJar,
        final String sha256,
        final Optional<ServerIconInstallPlan> serverIconPlan,
        final SourceTreeIdentity sourceIdentity,
        final RuntimeMetadataContractVerifier.VerificationEvidence metadataEvidence
    ) {
        RuntimeMetadataContractVerifier.VerifiedRuntimeMetadata verifiedMetadata =
            metadataEvidence.forPlan(sidePlan);
        RuntimeMetadataContractVerifier.RuntimeMetadata runtimeMetadata =
            verifiedMetadata.metadata();
        StringBuilder builder = new StringBuilder();
        builder.append("Sculk local runtime build report").append(System.lineSeparator());
        builder.append("sculkVersion=").append(SculkBuildVersion.current()).append(System.lineSeparator());
        builder.append("version=").append(request.version()).append(System.lineSeparator());
        builder.append("officialSourceVersion=").append(sidePlan.officialSourceVersion()).append(System.lineSeparator());
        builder.append("target=").append(sidePlan.target().id()).append(System.lineSeparator());
        builder.append("mojangSide=").append(sidePlan.mojangSide().id()).append(System.lineSeparator());
        builder.append("officialJar=").append(sidePlan.officialJar()).append(System.lineSeparator());
        builder.append("officialJarSha1=").append(sidePlan.officialJarSha1()).append(System.lineSeparator());
        builder.append("officialJarSha256=").append(sidePlan.officialJarSHA256()).append(System.lineSeparator());
        builder.append("expectedOfficialJarSize=").append(sidePlan.expectedOfficialJarSize()).append(System.lineSeparator());
        builder.append("outputJar=").append(outputJar).append(System.lineSeparator());
        builder.append("outputJarSha256=").append(sha256).append(System.lineSeparator());
        this.appendSourceAndJavaIdentity(builder, sourceIdentity);
        builder.append(serverIconPlan.map(ServerIconInstallPlan::reportLine).orElse("serverIcon=none")).append(System.lineSeparator());
        builder.append("patchSet=").append(sidePlan.patchSetDirectory()).append(System.lineSeparator());
        builder.append("patchSetId=").append(sidePlan.patchSetId()).append(System.lineSeparator());
        sidePlan.exactAdapterIdentity().ifPresent(identity -> builder.append("exactAdapter=")
            .append(identity.canonicalKey()).append(System.lineSeparator()));
        sidePlan.exactAdapterFingerprintSha256().ifPresent(fingerprint -> builder
            .append("exactAdapterFingerprintSha256=").append(fingerprint).append(System.lineSeparator()));
        builder.append("patchSetSha256=").append(sidePlan.patchSetSHA256()).append(System.lineSeparator());
        builder.append("overlaySourceSha256=").append(sidePlan.overlaySourceSHA256()).append(System.lineSeparator());
        builder.append("automatedVerification=passed").append(System.lineSeparator());
        builder.append("manualSmoke=not-run").append(System.lineSeparator());
        builder.append("validationIdentitySha256=").append(new ValidationIdentity(
            sourceIdentity,
            request.version(),
            sidePlan.officialSourceVersion(),
            sidePlan.officialJarSHA256(),
            sidePlan.patchSetSHA256(),
            sidePlan.overlaySourceSHA256(),
            sidePlan.target(),
            this.jvmEnvironment.vendor(),
            this.jvmEnvironment.version(),
            sha256,
            ValidationIdentity.AutomatedVerificationResult.PASSED,
            ValidationIdentity.ManualSmokeResult.NOT_RUN
        ).identitySHA256()).append(System.lineSeparator());
        builder.append("runtimeMetadata=").append(runtimeMetadata.summary()).append(System.lineSeparator());
        builder.append("capabilities=").append(String.join(",", runtimeMetadata.capabilities())).append(System.lineSeparator());
        builder.append("declaredSteps=").append(this.countOrigins(sidePlan, "declared")).append(System.lineSeparator());
        builder.append("inheritedSteps=").append(this.countOrigins(sidePlan, "inherited:")).append(System.lineSeparator());
        builder.append("overriddenSteps=").append(this.countOrigins(sidePlan, "overridden:")).append(System.lineSeparator());
        builder.append("transformedClasses=").append(String.join(",", this.transformedClasses(sidePlan))).append(System.lineSeparator());
        builder.append("injectedClasses=").append(String.join(",", this.injectedClasses(sidePlan))).append(System.lineSeparator());
        builder.append("injectedResources=").append(String.join(",", this.injectedResources(sidePlan))).append(System.lineSeparator());
        builder.append("injectedMetadata=").append(runtimeMetadata.metadataSource()).append(System.lineSeparator());
        builder.append("steps=").append(sidePlan.steps().size()).append(System.lineSeparator());
        for (int i = 0; i < sidePlan.steps().size(); i++) {
            PatchStep step = sidePlan.steps().get(i);
            this.appendStepLine(builder, i + 1, "", step, verifiedMetadata);
        }

        return builder.toString();
    }

    String buildComposedReport(
        final String version,
        final List<PatchDryRunResult.SidePlan> sidePlans,
        final Path outputJar,
        final String sha256,
        final SourceTreeIdentity sourceIdentity,
        final RuntimeMetadataContractVerifier.VerificationEvidence metadataEvidence
    ) {
        PatchDryRunResult.SidePlan first = sidePlans.getFirst();
        StringBuilder builder = new StringBuilder();
        builder.append("Sculk client runtime build report").append(System.lineSeparator());
        builder.append("sculkVersion=").append(SculkBuildVersion.current()).append(System.lineSeparator());
        builder.append("version=").append(version).append(System.lineSeparator());
        builder.append("officialSourceVersion=").append(first.officialSourceVersion()).append(System.lineSeparator());
        builder.append("target=").append(CANONICAL_CLIENT_TARGET_ID).append(System.lineSeparator());
        builder.append("components=").append(String.join(",", this.componentIds(sidePlans))).append(System.lineSeparator());
        builder.append("mojangSide=").append(first.mojangSide().id()).append(System.lineSeparator());
        builder.append("officialJar=").append(first.officialJar()).append(System.lineSeparator());
        builder.append("officialJarSha1=").append(first.officialJarSha1()).append(System.lineSeparator());
        builder.append("officialJarSha256=").append(first.officialJarSHA256()).append(System.lineSeparator());
        builder.append("expectedOfficialJarSize=").append(first.expectedOfficialJarSize()).append(System.lineSeparator());
        builder.append("outputJar=").append(outputJar).append(System.lineSeparator());
        builder.append("outputJarSha256=").append(sha256).append(System.lineSeparator());
        this.appendSourceAndJavaIdentity(builder, sourceIdentity);
        builder.append("patchSetIds=").append(String.join(",", sidePlans.stream().map(PatchDryRunResult.SidePlan::patchSetId).toList())).append(System.lineSeparator());
        builder.append("exactAdapters=").append(String.join(",", sidePlans.stream()
            .map(plan -> plan.exactAdapterIdentity().map(identity -> identity.canonicalKey()).orElse("unavailable"))
            .toList())).append(System.lineSeparator());
        builder.append("exactAdapterFingerprintsSha256=").append(String.join(",", sidePlans.stream()
            .map(plan -> plan.exactAdapterFingerprintSha256().orElse("unavailable"))
            .toList())).append(System.lineSeparator());
        builder.append("patchSets=").append(String.join(",", sidePlans.stream().map(plan -> plan.patchSetDirectory().toString()).toList())).append(System.lineSeparator());
        String patchSetSHA256 = this.composedDigest(sidePlans, PatchDryRunResult.SidePlan::patchSetSHA256);
        String overlaySourceSHA256 = this.composedDigest(sidePlans, PatchDryRunResult.SidePlan::overlaySourceSHA256);
        builder.append("patchSetSha256=").append(patchSetSHA256).append(System.lineSeparator());
        builder.append("overlaySourceSha256=").append(overlaySourceSHA256).append(System.lineSeparator());
        builder.append("automatedVerification=passed").append(System.lineSeparator());
        builder.append("manualSmoke=not-run").append(System.lineSeparator());
        boolean oneOfficialInput = sidePlans.stream().allMatch(plan ->
            first.officialSourceVersion().equals(plan.officialSourceVersion())
                && first.officialJarSHA256().equals(plan.officialJarSHA256())
        );
        if (!oneOfficialInput) {
            throw new PatcherException("Client components do not share one exact official input identity");
        }
        builder.append("validationIdentitySha256=").append(new ValidationIdentity(
            sourceIdentity,
            version,
            first.officialSourceVersion(),
            first.officialJarSHA256(),
            patchSetSHA256,
            overlaySourceSHA256,
            RuntimeTarget.CLIENT,
            this.jvmEnvironment.vendor(),
            this.jvmEnvironment.version(),
            sha256,
            ValidationIdentity.AutomatedVerificationResult.PASSED,
            ValidationIdentity.ManualSmokeResult.NOT_RUN
        ).identitySHA256()).append(System.lineSeparator());
        builder.append("runtimeMetadataEntries=").append(String.join(";", metadataEvidence.reportEntries(sidePlans))).append(System.lineSeparator());
        builder.append("transformedClasses=").append(String.join(",", this.transformedClasses(sidePlans))).append(System.lineSeparator());
        builder.append("injectedClasses=").append(String.join(",", this.injectedClasses(sidePlans))).append(System.lineSeparator());
        builder.append("injectedResources=").append(String.join(",", this.injectedResources(sidePlans))).append(System.lineSeparator());
        builder.append("steps=").append(sidePlans.stream().mapToInt(plan -> plan.steps().size()).sum()).append(System.lineSeparator());
        int stepIndex = 1;
        for (PatchDryRunResult.SidePlan sidePlan : sidePlans) {
            RuntimeMetadataContractVerifier.VerifiedRuntimeMetadata verifiedMetadata =
                metadataEvidence.forPlan(sidePlan);
            for (PatchStep step : sidePlan.steps()) {
                this.appendStepLine(
                    builder,
                    stepIndex++,
                    "[" + sidePlan.component().id() + "] ",
                    step,
                    verifiedMetadata
                );
            }
        }

        return builder.toString();
    }

    private void appendSourceAndJavaIdentity(
        final StringBuilder builder,
        final SourceTreeIdentity sourceIdentity
    ) {
        builder.append("sourceCommitSha=")
            .append(sourceIdentity.commitSHA().orElse("unavailable"))
            .append(System.lineSeparator());
        builder.append("workingTreeState=")
            .append(sourceIdentity.workingTreeState().id())
            .append(System.lineSeparator());
        builder.append("canonicalSourceSha256=")
            .append(sourceIdentity.canonicalSourceSHA256())
            .append(System.lineSeparator());
        builder.append("javaVendor=").append(this.jvmEnvironment.vendor()).append(System.lineSeparator());
        builder.append("javaVersion=").append(this.jvmEnvironment.version()).append(System.lineSeparator());
    }

    private String composedDigest(
        final List<PatchDryRunResult.SidePlan> sidePlans,
        final java.util.function.Function<PatchDryRunResult.SidePlan, String> identity
    ) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            sidePlans.stream()
                .sorted(java.util.Comparator.comparing(plan -> plan.component().id()))
                .map(plan -> plan.component().id() + "=" + identity.apply(plan) + "\n")
                .forEach(value -> digest.update(value.getBytes(StandardCharsets.UTF_8)));
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private void appendStepLine(
        final StringBuilder builder,
        final int index,
        final String prefix,
        final PatchStep step,
        final RuntimeMetadataContractVerifier.VerifiedRuntimeMetadata verifiedMetadata
    ) {
        builder.append(index).append(". ").append(prefix).append(step.id()).append(" [").append(step.type().id()).append("]")
            .append(" origin=").append(step.origin());
        if (step instanceof PatchStep.CopyOwnedFile copyOwnedFile) {
            step.containerJar().ifPresent(container -> builder.append(" in ").append(container));
            builder.append(" ").append(copyOwnedFile.sourceDescription()).append(" -> ").append(copyOwnedFile.target());
            if (copyOwnedFile.optionalSource()) {
                builder.append(" optionalSource=true");
            }
            this.appendRuntimeMetadata(builder, copyOwnedFile, verifiedMetadata);
        } else if (step instanceof PatchStep.CopyOwnedClass copyOwnedClass) {
            step.containerJar().ifPresent(container -> builder.append(" in ").append(container));
            builder.append(" ").append(copyOwnedClass.source()).append(" -> ").append(copyOwnedClass.target());
        } else if (step instanceof PatchStep.BytecodeHook bytecodeHook) {
            step.containerJar().ifPresent(container -> builder.append(" in ").append(container));
            builder.append(" transformedClass=")
                .append(bytecodeHook.targetClass())
                .append(" targetMethod=")
                .append(bytecodeHook.methodName())
                .append(bytecodeHook.methodDescriptor())
                .append(" hookMethod=")
                .append(bytecodeHook.hookClass())
                .append(".")
                .append(bytecodeHook.hookMethodName())
                .append(bytecodeHook.hookMethodDescriptor());
        } else if (step instanceof PatchStep.BytecodeHookAtOffset bytecodeHook) {
            step.containerJar().ifPresent(container -> builder.append(" in ").append(container));
            builder.append(" transformedClass=")
                .append(bytecodeHook.targetClass())
                .append(" targetMethod=")
                .append(bytecodeHook.methodName())
                .append(bytecodeHook.methodDescriptor())
                .append(" insertionPoint=offset ")
                .append(bytecodeHook.expectedOffset())
                .append(" opcode=")
                .append(opcodeName(bytecodeHook.expectedOpcode()))
                .append(" hookMethod=")
                .append(bytecodeHook.hookClass())
                .append(".")
                .append(bytecodeHook.hookMethodName())
                .append(bytecodeHook.hookMethodDescriptor());
        } else if (step instanceof PatchStep.BytecodeHookBeforeMethodCall bytecodeHook) {
            step.containerJar().ifPresent(container -> builder.append(" in ").append(container));
            builder.append(" transformedClass=")
                .append(bytecodeHook.targetClass())
                .append(" targetMethod=")
                .append(bytecodeHook.methodName())
                .append(bytecodeHook.methodDescriptor())
                .append(" insertionPoint=before ")
                .append(bytecodeHook.expectedInvokeOwner())
                .append(".")
                .append(bytecodeHook.expectedInvokeName())
                .append(bytecodeHook.expectedInvokeDescriptor())
                .append(" at offset ")
                .append(bytecodeHook.expectedInvokeOffset())
                .append(" hookMethod=")
                .append(bytecodeHook.hookClass())
                .append(".")
                .append(bytecodeHook.hookMethodName())
                .append(bytecodeHook.hookMethodDescriptor());
        } else if (step instanceof PatchStep.BytecodeReplaceExactInvoke replaceInvoke) {
            step.containerJar().ifPresent(container -> builder.append(" in ").append(container));
            builder.append(" transformedClass=")
                .append(replaceInvoke.targetClass())
                .append(" targetMethod=")
                .append(replaceInvoke.methodName())
                .append(replaceInvoke.methodDescriptor())
                .append(" replacementPoint=");
            replaceInvoke.expectedClassSha256()
                .ifPresent(value -> builder.append("classSha256=").append(value).append(" "));
            builder
                .append(opcodeName(replaceInvoke.expectedInvokeOpcode()))
                .append(" ")
                .append(replaceInvoke.expectedInvokeOwner())
                .append(".")
                .append(replaceInvoke.expectedInvokeName())
                .append(replaceInvoke.expectedInvokeDescriptor())
                .append(" at offset ")
                .append(replaceInvoke.expectedInvokeOffset())
                .append(" replacementMethod=")
                .append(replaceInvoke.replacementStaticOwner())
                .append(".")
                .append(replaceInvoke.replacementStaticName())
                .append(replaceInvoke.replacementStaticDescriptor());
            replaceInvoke.requiredMethodStringConstant()
                .ifPresent(value -> builder.append(" requiredMethodStringConstant=").append(value));
        } else if (step instanceof PatchStep.BytecodeReplaceExactInstantiation replaceInstantiation) {
            step.containerJar().ifPresent(container -> builder.append(" in ").append(container));
            builder.append(" transformedClass=")
                .append(replaceInstantiation.targetClass())
                .append(" targetMethod=")
                .append(replaceInstantiation.methodName())
                .append(replaceInstantiation.methodDescriptor())
                .append(" replacementPoint=NEW ")
                .append(replaceInstantiation.expectedType())
                .append(" at offset ")
                .append(replaceInstantiation.expectedNewOffset())
                .append(" and invokespecial <init>")
                .append(replaceInstantiation.expectedConstructorDescriptor())
                .append(" at offset ")
                .append(replaceInstantiation.expectedConstructorOffset())
                .append(" replacementType=")
                .append(replaceInstantiation.replacementType());
        } else if (step instanceof PatchStep.BytecodeReplaceExactFieldAccess replaceFieldAccess) {
            step.containerJar().ifPresent(container -> builder.append(" in ").append(container));
            builder.append(" transformedClass=")
                .append(replaceFieldAccess.targetClass())
                .append(" targetMethod=")
                .append(replaceFieldAccess.methodName())
                .append(replaceFieldAccess.methodDescriptor())
                .append(" replacementPoint=")
                .append(opcodeName(replaceFieldAccess.expectedFieldOpcode()))
                .append(" ")
                .append(replaceFieldAccess.expectedFieldOwner())
                .append(".")
                .append(replaceFieldAccess.expectedFieldName())
                .append(":")
                .append(replaceFieldAccess.expectedFieldDescriptor())
                .append(" at offset ")
                .append(replaceFieldAccess.expectedFieldOffset())
                .append(" replacementMethod=")
                .append(replaceFieldAccess.replacementStaticOwner())
                .append(".")
                .append(replaceFieldAccess.replacementStaticName())
                .append(replaceFieldAccess.replacementStaticDescriptor());
            replaceFieldAccess.requiredContextStringConstant()
                .ifPresent(value -> builder.append(" requiredContextStringConstant=").append(value)
                    .append(" contextBefore=").append(replaceFieldAccess.contextBefore())
                    .append(" contextAfter=").append(replaceFieldAccess.contextAfter()));
        } else if (step instanceof PatchStep.BytecodeReplaceExactIntConstant replaceIntConstant) {
            step.containerJar().ifPresent(container -> builder.append(" in ").append(container));
            builder.append(" transformedClass=")
                .append(replaceIntConstant.targetClass())
                .append(" targetMethod=")
                .append(replaceIntConstant.methodName())
                .append(replaceIntConstant.methodDescriptor())
                .append(" replacementPoint=")
                .append(opcodeName(replaceIntConstant.expectedOpcode()))
                .append(" ")
                .append(replaceIntConstant.expectedValue())
                .append(" at offset ")
                .append(replaceIntConstant.expectedOffset())
                .append(" replacementValue=")
                .append(replaceIntConstant.replacementValue());
            replaceIntConstant.requiredContextStringConstant()
                .ifPresent(value -> builder.append(" requiredContextStringConstant=").append(value)
                    .append(" contextBefore=").append(replaceIntConstant.contextBefore())
                    .append(" contextAfter=").append(replaceIntConstant.contextAfter()));
        } else if (step instanceof PatchStep.BytecodeReplaceExactPlayerChunkSelection replaceSelection) {
            step.containerJar().ifPresent(container -> builder.append(" in ").append(container));
            builder.append(" transformedClass=")
                .append(replaceSelection.targetClass())
                .append(" targetMethod=")
                .append(replaceSelection.methodName())
                .append(replaceSelection.methodDescriptor())
                .append(" expectedClassSha256=")
                .append(replaceSelection.expectedClassSha256())
                .append(" replacementMethod=")
                .append(replaceSelection.replacementStaticOwner())
                .append(".")
                .append(replaceSelection.replacementStaticName())
                .append(replaceSelection.replacementStaticDescriptor());
        } else if (step instanceof PatchStep.ReplaceExactStringConstant replaceString) {
            step.containerJar().ifPresent(container -> builder.append(" in ").append(container));
            builder.append(" transformedClass=")
                .append(replaceString.targetClass())
                .append(" targetMethod=")
                .append(replaceString.methodName())
                .append(replaceString.methodDescriptor())
                .append(" expectedValue=")
                .append(replaceString.expectedValue())
                .append(" replacementValue=")
                .append(replaceString.replacementValue());
        } else if (step instanceof PatchStep.ReplaceExactStringConcatRecipe replaceRecipe) {
            step.containerJar().ifPresent(container -> builder.append(" in ").append(container));
            builder.append(" transformedClass=")
                .append(replaceRecipe.targetClass())
                .append(" targetMethod=")
                .append(replaceRecipe.methodName())
                .append(replaceRecipe.methodDescriptor())
                .append(" expectedRecipe=")
                .append(escapeControlCharacters(replaceRecipe.expectedValue()))
                .append(" replacementRecipe=")
                .append(escapeControlCharacters(replaceRecipe.replacementValue()));
        } else if (step instanceof PatchStep.ReplaceExactEnumBooleanConstructorArgument replaceEnumBoolean) {
            step.containerJar().ifPresent(container -> builder.append(" in ").append(container));
            builder.append(" transformedClass=")
                .append(replaceEnumBoolean.targetClass())
                .append(" enumConstant=")
                .append(replaceEnumBoolean.enumConstantName())
                .append(" constructorDescriptor=")
                .append(replaceEnumBoolean.constructorDescriptor())
                .append(" expectedValue=")
                .append(replaceEnumBoolean.expectedValue())
                .append(" replacementValue=")
                .append(replaceEnumBoolean.replacementValue());
        } else {
            step.containerJar().ifPresent(container -> builder.append(" in ").append(container));
        }
        if (!step.description().isBlank()) {
            builder.append(" - ").append(step.description());
        }
        builder.append(System.lineSeparator());
    }

    private void appendRuntimeMetadata(
        final StringBuilder builder,
        final PatchStep.CopyOwnedFile copyOwnedFile,
        final RuntimeMetadataContractVerifier.VerifiedRuntimeMetadata verifiedMetadata
    ) {
        if (!verifiedMetadata.describes(copyOwnedFile)) {
            return;
        }

        RuntimeMetadataContractVerifier.RuntimeMetadata metadata =
            verifiedMetadata.metadata();
        builder.append(" metadata(")
            .append(metadata.summary().replace(",", ", "))
            .append(", capabilities=")
            .append(String.join(",", metadata.capabilities()))
            .append(")");
    }

    private long countOrigins(final PatchDryRunResult.SidePlan sidePlan, final String prefix) {
        return sidePlan.steps().stream()
            .filter(step -> step.origin().startsWith(prefix))
            .count();
    }

    private List<String> transformedClasses(final PatchDryRunResult.SidePlan sidePlan) {
        return sidePlan.steps().stream()
            .filter(step -> step instanceof PatchStep.BytecodeHook
                || step instanceof PatchStep.BytecodeHookAtOffset
                || step instanceof PatchStep.BytecodeHookBeforeMethodCall
                || step instanceof PatchStep.BytecodeReplaceExactInvoke
                || step instanceof PatchStep.BytecodeReplaceExactInstantiation
                || step instanceof PatchStep.BytecodeReplaceExactFieldAccess
                || step instanceof PatchStep.BytecodeReplaceExactIntConstant
                || step instanceof PatchStep.BytecodeReplaceExactPlayerChunkSelection
                || step instanceof PatchStep.ReplaceExactStringConstant
                || step instanceof PatchStep.ReplaceExactStringConcatRecipe
                || step instanceof PatchStep.ReplaceExactEnumBooleanConstructorArgument)
            .map(step -> {
                if (step instanceof PatchStep.BytecodeHook bytecodeHook) {
                    return bytecodeHook.containerJar()
                        .map(container -> container + "!" + bytecodeHook.targetClass())
                        .orElse(bytecodeHook.targetClass());
                }

                if (step instanceof PatchStep.BytecodeHookAtOffset bytecodeHook) {
                    return bytecodeHook.containerJar()
                        .map(container -> container + "!" + bytecodeHook.targetClass())
                        .orElse(bytecodeHook.targetClass());
                }

                if (step instanceof PatchStep.BytecodeHookBeforeMethodCall bytecodeHook) {
                    return bytecodeHook.containerJar()
                        .map(container -> container + "!" + bytecodeHook.targetClass())
                        .orElse(bytecodeHook.targetClass());
                }

                if (step instanceof PatchStep.BytecodeReplaceExactInvoke replaceInvoke) {
                    return replaceInvoke.containerJar()
                        .map(container -> container + "!" + replaceInvoke.targetClass())
                        .orElse(replaceInvoke.targetClass());
                }

                if (step instanceof PatchStep.BytecodeReplaceExactInstantiation replaceInstantiation) {
                    return replaceInstantiation.containerJar()
                        .map(container -> container + "!" + replaceInstantiation.targetClass())
                        .orElse(replaceInstantiation.targetClass());
                }

                if (step instanceof PatchStep.BytecodeReplaceExactFieldAccess replaceFieldAccess) {
                    return replaceFieldAccess.containerJar()
                        .map(container -> container + "!" + replaceFieldAccess.targetClass())
                        .orElse(replaceFieldAccess.targetClass());
                }

                if (step instanceof PatchStep.BytecodeReplaceExactIntConstant replaceIntConstant) {
                    return replaceIntConstant.containerJar()
                        .map(container -> container + "!" + replaceIntConstant.targetClass())
                        .orElse(replaceIntConstant.targetClass());
                }

                if (step instanceof PatchStep.BytecodeReplaceExactPlayerChunkSelection replaceSelection) {
                    return replaceSelection.containerJar()
                        .map(container -> container + "!" + replaceSelection.targetClass())
                        .orElse(replaceSelection.targetClass());
                }

                if (step instanceof PatchStep.ReplaceExactStringConstant replaceString) {
                    return replaceString.containerJar()
                        .map(container -> container + "!" + replaceString.targetClass())
                        .orElse(replaceString.targetClass());
                }

                if (step instanceof PatchStep.ReplaceExactStringConcatRecipe replaceRecipe) {
                    return replaceRecipe.containerJar()
                        .map(container -> container + "!" + replaceRecipe.targetClass())
                        .orElse(replaceRecipe.targetClass());
                }

                PatchStep.ReplaceExactEnumBooleanConstructorArgument replaceEnumBoolean = (PatchStep.ReplaceExactEnumBooleanConstructorArgument) step;
                return replaceEnumBoolean.containerJar()
                    .map(container -> container + "!" + replaceEnumBoolean.targetClass())
                    .orElse(replaceEnumBoolean.targetClass());
            })
            .toList();
    }

    private List<String> transformedClasses(final List<PatchDryRunResult.SidePlan> sidePlans) {
        return sidePlans.stream()
            .flatMap(sidePlan -> this.transformedClasses(sidePlan).stream())
            .toList();
    }

    private static String opcodeName(final int opcode) {
        return switch (opcode) {
            case 0x2A -> "aload_0";
            case 0x2B -> "aload_1";
            case 0x2C -> "aload_2";
            case 0x2D -> "aload_3";
            case 0xB1 -> "return";
            case 0x10 -> "bipush";
            case 0xB2 -> "getstatic";
            case 0xB4 -> "getfield";
            case 0xB6 -> "invokevirtual";
            case 0xB7 -> "invokespecial";
            case 0xB8 -> "invokestatic";
            case 0xB9 -> "invokeinterface";
            default -> "0x%02X".formatted(opcode);
        };
    }

    private static String escapeControlCharacters(final String value) {
        return value.replace("\u0001", "\\u0001");
    }

    private List<String> injectedResources(final PatchDryRunResult.SidePlan sidePlan) {
        return sidePlan.steps().stream()
            .filter(PatchStep.CopyOwnedFile.class::isInstance)
            .map(PatchStep.CopyOwnedFile.class::cast)
            .map(step -> step.containerJar()
                .map(container -> container + "!" + step.target())
                .orElse(step.target()))
            .toList();
    }

    private List<String> injectedResources(final List<PatchDryRunResult.SidePlan> sidePlans) {
        return sidePlans.stream()
            .flatMap(sidePlan -> this.injectedResources(sidePlan).stream())
            .toList();
    }

    private List<String> injectedClasses(final PatchDryRunResult.SidePlan sidePlan) {
        return sidePlan.steps().stream()
            .filter(PatchStep.CopyOwnedClass.class::isInstance)
            .map(PatchStep.CopyOwnedClass.class::cast)
            .map(step -> step.containerJar()
                .map(container -> container + "!" + step.target())
                .orElse(step.target()))
            .toList();
    }

    private List<String> injectedClasses(final List<PatchDryRunResult.SidePlan> sidePlans) {
        return sidePlans.stream()
            .flatMap(sidePlan -> this.injectedClasses(sidePlan).stream())
            .toList();
    }

    private List<String> componentIds(final List<PatchDryRunResult.SidePlan> sidePlans) {
        return sidePlans.stream().map(sidePlan -> sidePlan.component().id()).toList();
    }

    record JVMEnvironmentIdentity(String vendor, String version) {
        JVMEnvironmentIdentity {
            if (vendor == null || vendor.isBlank() || version == null || version.isBlank()) {
                throw new IllegalArgumentException("Invalid JVM environment identity");
            }
        }

        static JVMEnvironmentIdentity current() {
            return new JVMEnvironmentIdentity(
                System.getProperty("java.vendor"),
                System.getProperty("java.version")
            );
        }
    }

}
