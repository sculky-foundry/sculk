# Patching model

Sculk patching is exact-version and exact-target. Every hook, class, descriptor, offset, hash, and runtime target must be declared and verified.

Patch execution starts from the selected
[Exact Minecraft adapter](MINECRAFT-ADAPTERS.md), which binds one exact
version, official source, target, component, Mojang side, resolved patch
contract, runtime metadata, and overlay ABI. A patch directory must not be
selected independently of that adapter identity.

Allowed patch operations:

```text
stripSignatures
copyOwnedFile
copyOwnedClass
bytecodeHook for exact static no-arg hooks
bytecodeHookAtOffset and bytecodeHookBeforeMethodCall for exact insertion sites
bytecodeReplaceExactInvoke for exact same-stack invocation replacement
bytecodeReplaceExactInstantiation for exact constructor replacement
bytecodeReplaceExactFieldAccess for exact same-stack field replacement
bytecodeReplaceExactIntConstant for exact integer replacement
bytecodeReplaceExactPlayerChunkSelection for the pinned chunk-selection contract
replaceExactStringConstant for exact string constants
replaceExactStringConcatRecipe for exact concat recipes
replaceExactEnumBooleanConstructorArgument for exact enum construction
explicit nested jar targets
read-only target inspection
```

`PatchStepType` and `PatchStepDecoder` define the accepted operation IDs and
required fields. The [current source matrix](MINECRAFT-ADAPTERS.md#current-source-matrix)
identifies the exact client, integrated-server, and dedicated-server patch roots.
An installed GUI pack's metadata range may be combined with an identical owned
pack during launcher publication; that is not a Minecraft bytecode transform
or permission to reuse a patch contract for another release.

Forbidden without a dedicated runtime request:

```text
broad bytecode rewrite
fuzzy hook matching
decompilation or remapping
source patching
reflection shortcuts around missing hook points
off-target launcher profile writes
off-thread live Minecraft mutation without explicit proof
```

Safety commands are read-only except for an owned release-status report:

```text
verify
repair-plan
remove-dry-run
release-status
```

Manual evidence must be exact-version and exact-target. Its content address uses the evidence-excluded canonical source digest plus exact Minecraft input, patch, overlay, target, Java, verification, and runtime identities. The source-freeze Git commit remains a separate provenance field: final readiness verifies that it is a clean ancestor of the clean release commit and that both commits resolve to the same canonical digest. This permits the tracked evidence commit without a literal commit self-reference. Do not add smoke or stress evidence unless the user has actually run and confirmed it.

## Internal service boundaries

The Java patcher keeps command policy, artefact custody, plan resolution,
transformation, assembly, verification, reporting, and installation as separate
change axes:

```text
InstallerCommandHandler
  -> WorkspaceCommandRunner
       -> OfficialArtifactSession
            -> OfficialJarDownloader -> HTTPResourceClient
            -> SHA1Verifier
  -> PatchDryRunExecutor
       -> PatchSetManifestLoader
            -> PatchPlanResolver
            -> PatchStepDecoder -> PatchContractVerifier
  -> OverlayCompiler -> MinecraftOverlayStubCatalog
  -> LocalRuntimeBuilder
       -> RuntimeAssembler
            -> PatchTransformationService
                 -> ClassFileHookInjector
                      -> JDKClassFileTransformer
            -> RuntimeVerifier
                 -> RuntimeMetadataContractVerifier
                 -> OverlayABIVerifier
                 -> AssembledRuntimeJVMVerifier
       -> RuntimeBuildReportWriter
       -> LocalRuntimePublicationStore
  -> LauncherProfileInstaller
       -> LauncherProfileService
       -> LauncherTransactionStore
```

Dependencies point from lifecycle orchestration toward narrower services.
Artefact acquisition does not know patch manifests. Plan resolution does not
know archive assembly or installation. Transformation does not publish files or
write reports. Reporting consumes immutable verification evidence from the
assembled bytes. Installation consumes a verified runtime and does not invoke
the transformation layer.

The boundaries are concrete classes unless platform variation or deterministic
testing already requires an interface. Patch contract violations continue to
throw immediately; there is no diagnostic accumulator that could permit a
partially accepted plan.

Template inheritance is only an authoring mechanism. Each adapter pins the
canonical fully resolved patch-step contract with
`expectedResolvedPatchContractSha256`; a template or override change therefore
requires explicit acknowledgement by every affected exact adapter.
