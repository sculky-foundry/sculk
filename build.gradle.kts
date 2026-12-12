import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.Properties
import java.util.zip.ZipFile
import org.gradle.api.tasks.bundling.AbstractArchiveTask

plugins {
    base
    `java-base`
}

val sculkVersion = providers.gradleProperty("sculkVersion").get()
val sculkJavaVersion = providers.gradleProperty("sculkJavaVersion").get().toInt()
val expectedGradleWrapperSHA256 = "7a9ce74cff467ca1bf60a4fcd9f05185acceda4d0f382434d393e17864262c5d"
val expectedGradleDistributionURL = "https://services.gradle.org/distributions/gradle-9.7.1-bin.zip"
val expectedGradleDistributionSHA256 = "acd53f1edaf02f1a8ff99879f8a34b302661a057d9b063ae9e35b552f804d20a"
val sourceAuditIncludes = listOf(
    ".github/**",
    ".gitattributes",
    ".gitignore",
    "CONTRIBUTING.md",
    "LICENSE",
    "README.md",
    "SECURITY.md",
    "THIRD-PARTY-NOTICES.md",
    "assets.sculk",
    "build.gradle.kts",
    "docs/**",
    "gradle.properties",
    "gradle/verification-metadata.xml",
    "gradle/wrapper/gradle-wrapper.jar",
    "gradle/wrapper/gradle-wrapper.properties",
    "gradlew",
    "gradlew.bat",
    "installer/build.gradle.kts",
    "installer/gradle.lockfile",
    "installer/src/**",
    "manifests/**",
    "overlays/**",
    "patcher/build.gradle.kts",
    "patcher/gradle.lockfile",
    "patcher/src/**",
    "patches/**",
    "scripts/**",
    "settings.gradle.kts",
    "tools/**"
)
val sourceAuditExcludes = listOf(
    "_/**",
    "**/*.jar",
    "**/*.class",
    "**/*.dll",
    "**/*.dylib",
    "**/*.exe",
    "**/*.hprof",
    "**/*.jfr",
    "**/*.log",
    "**/*.so",
    "**/*.tar.gz",
    "**/*.tmp",
    "**/*.zip",
    "**/build/**",
    "**/crash-reports/**",
    "**/.minecraft/**",
    "**/logs/**",
    "**/node_modules/**",
    "**/saves/**",
    "**/smoke-world*/**",
    "**/worlds/**",
    "patches/client/*/font/MinecraftFive-Regular.ttf",
    "patches/client/*/font/MinecraftFive-Bold.ttf",
    "patches/client/*/menu-theme/**",
    "patches/client/*/resource-pack/**",
    ".cache/**",
    ".generated/**",
    ".git/**",
    ".gradle/**",
    ".secrets/**",
    "**/*.tgz"
)

val publicationFilePolicy = groovy.json.JsonSlurper().parse(file("manifests/publication-policy.json")) as Map<*, *>
val privateSourceFileNames = (publicationFilePolicy["privateFileNames"] as List<*>)
    .map { (it as String).lowercase() }.toSet()
val privateSourceDirectories = (publicationFilePolicy["privateDirectoryNames"] as List<*>)
    .map { (it as String).lowercase() }.toSet()
val privateSourceFilePatterns = (publicationFilePolicy["privateFileNamePatterns"] as List<*>)
    .map { Regex(it as String, RegexOption.IGNORE_CASE) }

fun isPrivateSourceFile(relative: String): Boolean {
    val name = relative.substringAfterLast('/')
    return name.lowercase() in privateSourceFileNames || privateSourceFilePatterns.any { it.containsMatchIn(name) }
}

fun gitSourcePaths(vararg options: String): List<String> {
    val process = ProcessBuilder(
        "git", "-c", "core.ignorecase=false", "ls-files", "-z", "--exclude-standard", *options
    )
        .directory(rootDir)
        .redirectErrorStream(true)
        .start()
    val output = process.inputStream.readAllBytes()
    val exitCode = process.waitFor()
    if (exitCode != 0) {
        throw GradleException("git-aware source inventory failed with exit code $exitCode")
    }
    return output.toString(Charsets.UTF_8)
        .split('\u0000')
        .filter(String::isNotBlank)
}

val canonicalSourcePaths = providers.provider {
    val ignoredTracked = gitSourcePaths("--cached", "--ignored").toHashSet()
    gitSourcePaths("--cached", "--others")
        .filterNot { it in ignoredTracked }
        .filter { relative -> !hasLocalDirectory(relative) && !isPrivateSourceFile(relative) }
        .filter { relative ->
            sourceAuditIncludes.any { pattern ->
                org.apache.tools.ant.types.selectors.SelectorUtils.matchPath(pattern, relative, true)
            }
        }
        .filter { relative ->
            relative == "gradle/wrapper/gradle-wrapper.jar"
                || sourceAuditExcludes.none { pattern ->
                    org.apache.tools.ant.types.selectors.SelectorUtils.matchPath(pattern, relative, false)
                }
        }
        .sorted()
}

fun hasLocalDirectory(relative: String): Boolean = relative.split('/').dropLast(1)
    .withIndex().any { (index, name) ->
        name.lowercase() in privateSourceDirectories || (name.startsWith(".") && !(index == 0 && name == ".github"))
    }

fun isExistingUnlinkedSourcePath(relative: String): Boolean {
    val workspace = rootDir.toPath().toAbsolutePath().normalize()
    val candidate = workspace.resolve(relative).normalize()
    if (!candidate.startsWith(workspace)) {
        throw GradleException("Source-audit path escapes the workspace: $relative")
    }
    if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
        return false
    }
    var current = workspace
    for (segment in workspace.relativize(candidate)) {
        current = current.resolve(segment)
        val attributes = Files.readAttributes(
            current,
            BasicFileAttributes::class.java,
            LinkOption.NOFOLLOW_LINKS
        )
        if (attributes.isSymbolicLink || attributes.isOther) {
            throw GradleException("Source-audit path contains a link-like segment: $relative")
        }
        if (current != candidate && !attributes.isDirectory) {
            throw GradleException("Source-audit path has a non-directory parent: $relative")
        }
        if (current == candidate && !attributes.isRegularFile) {
            throw GradleException("Source-audit inventory contains a non-file path: $relative")
        }
    }
    // On Windows a stale index entry can still resolve after a case-only rename.
    return workspace.relativize(candidate.toRealPath(LinkOption.NOFOLLOW_LINKS)).joinToString("/") == relative
}

val canonicalExistingSourcePaths = providers.provider {
    canonicalSourcePaths.get().filter(::isExistingUnlinkedSourcePath)
}

extra["sculkCanonicalSourcePaths"] = canonicalExistingSourcePaths

fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) {
                break
            }
            if (read > 0) {
                digest.update(buffer, 0, read)
            }
        }
    }
    return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
}

val verifyGradleWrapperIntegrity = tasks.register("verifyGradleWrapperIntegrity") {
    group = "verification"
    description = "Verifies the committed Gradle 9.7.1 wrapper and pinned distribution identity."
    val wrapperJar = file("gradle/wrapper/gradle-wrapper.jar")
    val wrapperProperties = file("gradle/wrapper/gradle-wrapper.properties")
    inputs.files(wrapperJar, wrapperProperties)

    doLast {
        val actualWrapperSHA256 = sha256(wrapperJar)
        if (actualWrapperSHA256 != expectedGradleWrapperSHA256) {
            throw GradleException(
                "Gradle wrapper JAR SHA-256 mismatch: expected $expectedGradleWrapperSHA256, actual $actualWrapperSHA256"
            )
        }
        val properties = Properties()
        wrapperProperties.inputStream().use(properties::load)
        val distributionURL = properties.getProperty("distributionUrl")
        val distributionSHA256 = properties.getProperty("distributionSha256Sum")
        if (distributionURL != expectedGradleDistributionURL
            || distributionSHA256 != expectedGradleDistributionSHA256) {
            throw GradleException(
                "Gradle distribution identity is not the approved 9.7.1 binary distribution"
            )
        }
    }
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(sculkJavaVersion))
    }
}

allprojects {
    group = "io.sculk"
    version = sculkVersion

    dependencyLocking {
        lockAllConfigurations()
    }
}

subprojects {
    plugins.apply("java")

    extensions.configure<JavaPluginExtension>("java") {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(sculkJavaVersion))
        }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release.set(sculkJavaVersion)
    }

    tasks.withType<Test>().configureEach {
        // On macOS the system temporary directory can traverse the /var symlink.
        val temporaryRoot = providers.systemProperty("java.io.tmpdir").get()
        systemProperty("java.io.tmpdir", Path.of(temporaryRoot).toRealPath().toString())
    }

    tasks.register("resolveCiDependencies") {
        group = "verification"
        description = "Resolves the locked build and test dependencies before CI verification."
        val classpaths = listOf("compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath")
            .map { configurations.named(it) }
        doLast {
            classpaths.forEach { it.get().resolve() }
        }
    }

    tasks.withType<Jar>().configureEach {
        manifest.attributes["Implementation-Title"] = "Sculk"
        manifest.attributes["Implementation-Version"] = sculkVersion
    }

    tasks.withType<AbstractArchiveTask>().configureEach {
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }
}

val verifyJavaToolchain = tasks.register("verifyJavaToolchain") {
    group = "verification"
    description = "Verifies the authoritative Sculk JDK toolchain."

    val compilerProvider = javaToolchains.compilerFor {
        languageVersion.set(JavaLanguageVersion.of(sculkJavaVersion))
    }
    inputs.property("sculkJavaVersion", sculkJavaVersion)

    doLast {
        val compiler = try {
            compilerProvider.get()
        } catch (exception: Exception) {
            throw GradleException(
                "Sculk requires JDK $sculkJavaVersion. No matching JDK toolchain is available.",
                exception
            )
        }
        val detected = compiler.metadata.languageVersion.asInt()
        val path = compiler.metadata.installationPath.asFile
        if (detected != sculkJavaVersion) {
            throw GradleException(
                "Sculk requires JDK $sculkJavaVersion. Detected JDK $detected at $path."
            )
        }
        logger.lifecycle("Sculk JDK $detected toolchain: $path")
    }
}

val sourceAuditFiles = files(canonicalExistingSourcePaths.map { paths -> paths.map(rootDir::resolve) })
val sourceAuditManifest = layout.buildDirectory.file("generated/source-audit/source-manifest.tsv")
val sourceAuditGitIgnore = layout.buildDirectory.file("generated/source-audit/gitignore-source")
val sourceAuditGitAttributes = layout.buildDirectory.file("generated/source-audit/gitattributes-source")

val generateSourceAuditManifest = tasks.register("generateSourceAuditManifest") {
    group = "distribution"
    description = "Generates the deterministic Sculk source-audit path, size, and SHA-256 manifest."
    inputs.files(sourceAuditFiles)
    outputs.file(sourceAuditManifest)
    outputs.file(sourceAuditGitIgnore)
    outputs.file(sourceAuditGitAttributes)

    doLast {
        val output = sourceAuditManifest.get().asFile
        output.parentFile.mkdirs()
        val lines = sourceAuditFiles.files
            .filter(File::isFile)
            .sortedBy { it.relativeTo(rootDir).invariantSeparatorsPath }
            .map { file ->
                val path = file.relativeTo(rootDir).invariantSeparatorsPath
                "${sha256(file)}\t${file.length()}\t$path"
            }
        output.writeText(lines.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
        file(".gitignore").copyTo(sourceAuditGitIgnore.get().asFile, overwrite = true)
        file(".gitattributes").copyTo(sourceAuditGitAttributes.get().asFile, overwrite = true)
    }
}

val sourceAuditArchive = tasks.register<Zip>("sourceAuditArchive") {
    group = "distribution"
    description = "Builds the allowlist-only deterministic Sculk source-audit archive."
    dependsOn(generateSourceAuditManifest)
    archiveFileName.set("sculk-$sculkVersion-source-audit.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    includeEmptyDirs = false

    from(rootDir) {
        include(canonicalExistingSourcePaths.get().filterNot { it == ".gitignore" || it == ".gitattributes" })
    }
    from(sourceAuditGitAttributes) {
        rename { ".gitattributes" }
    }
    from(sourceAuditGitIgnore) {
        rename { ".gitignore" }
    }
    from(sourceAuditManifest) {
        rename { "SOURCE-MANIFEST.tsv" }
    }
}

val verifySourceAuditArchive = tasks.register("verifySourceAuditArchive") {
    group = "verification"
    description = "Inspects the produced source-audit ZIP and verifies its embedded manifest."
    dependsOn(sourceAuditArchive)
    inputs.file(sourceAuditArchive.flatMap { it.archiveFile })

    doLast {
        val archive = sourceAuditArchive.get().archiveFile.get().asFile
        ZipFile(archive).use { zip ->
            val entries = zip.entries().asSequence().filterNot { it.isDirectory }.toList()
            val names = entries.map { it.name }.toSet()
            val forbidden = names.filter { name ->
                hasLocalDirectory(name) || isPrivateSourceFile(name) || (name.endsWith(".jar", ignoreCase = true)
                    && name != "gradle/wrapper/gradle-wrapper.jar")
                    || name.endsWith(".class", ignoreCase = true)
                    || name.endsWith(".dll", ignoreCase = true)
                    || name.endsWith(".dylib", ignoreCase = true)
                    || name.endsWith(".exe", ignoreCase = true)
                    || name.endsWith(".hprof", ignoreCase = true)
                    || name.endsWith(".jfr", ignoreCase = true)
                    || name.endsWith(".log", ignoreCase = true)
                    || name.endsWith(".so", ignoreCase = true)
                    || name.endsWith(".tar.gz", ignoreCase = true)
                    || name.endsWith(".tgz", ignoreCase = true)
                    || name.endsWith(".tmp", ignoreCase = true)
                    || name.endsWith(".zip", ignoreCase = true)
                    || name == "_" || name.startsWith("_/")
                    || name.startsWith(".cache/")
                    || name.startsWith(".generated/")
                    || name.startsWith(".git/")
                    || name.startsWith(".gradle/")
                    || name.startsWith(".secrets/")
                    || name == "node_modules" || name.contains("/node_modules/")
                    || name == "logs" || name.contains("/logs/")
                    || name == "crash-reports" || name.contains("/crash-reports/")
                    || name == ".minecraft" || name.contains("/.minecraft/")
                    || name == "saves" || name.contains("/saves/")
                    || name == "worlds" || name.contains("/worlds/")
                    || name.contains("/smoke-world")
                    || name == "build" || name.startsWith("build/")
                    || name.contains("/build/")
            }
            if (forbidden.isNotEmpty()) {
                throw GradleException("Forbidden source-audit archive entries: ${forbidden.sorted()}")
            }

            val manifestEntry = zip.getEntry("SOURCE-MANIFEST.tsv")
                ?: throw GradleException("Source-audit archive is missing SOURCE-MANIFEST.tsv")
            val expected = zip.getInputStream(manifestEntry).bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.filter(String::isNotBlank).associate { line ->
                    val fields = line.split('\t', limit = 3)
                    if (fields.size != 3) {
                        throw GradleException("Malformed source-audit manifest row: $line")
                    }
                    fields[2] to Pair(fields[0], fields[1].toLong())
                }
            }
            val actualNames = names - "SOURCE-MANIFEST.tsv"
            if (actualNames != expected.keys) {
                throw GradleException(
                    "Source-audit ZIP paths differ from the manifest: missing=${expected.keys - actualNames}, extra=${actualNames - expected.keys}"
                )
            }
            for (entry in entries.filterNot { it.name == "SOURCE-MANIFEST.tsv" }) {
                val bytes = zip.getInputStream(entry).use { it.readAllBytes() }
                val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { byte -> "%02x".format(byte) }
                val (expectedHash, expectedSize) = expected.getValue(entry.name)
                if (digest != expectedHash || bytes.size.toLong() != expectedSize) {
                    throw GradleException("Source-audit manifest mismatch for ${entry.name}")
                }
            }
        }
    }
}

val installerDistribution = project(":installer").layout.buildDirectory.file(
    "distributions/sculk-installer-$sculkVersion.zip"
)
val nodeCommand = if (System.getProperty("os.name").lowercase().contains("windows")) {
    "node.exe"
} else {
    "node"
}
val releaseRadarDirectory = layout.projectDirectory.dir("tools/release-radar")
val releaseRadarPolicy = layout.projectDirectory.file("manifests/release-radar-policy.json")
val releaseRadarMode = providers.gradleProperty("sculkReleaseRadarMode")
    .orElse("dry-run")
    .map { it.lowercase() }

val repositoryToolsTest = tasks.register<Exec>("repositoryToolsTest") {
    group = "verification"
    description = "Runs repository policy tests directly with Node.js, without package-manager tooling."
    commandLine(listOf(nodeCommand, "--test") + fileTree("tools/test").matching { include("*.test.mjs") }.files.sortedBy { it.name }.map { it.absolutePath })
}

val releaseRadarTest = tasks.register<Exec>("releaseRadarTest") {
    group = "verification"
    description = "Runs the dependency-free, fixture-only Release Radar regression suite without live services."
    val testFiles = fileTree(releaseRadarDirectory.dir("test")) {
        include("*.test.mjs")
    }.files.sortedBy(File::getName)
    commandLine(listOf(nodeCommand, "--test") + testFiles.map(File::getAbsolutePath))
    inputs.files(fileTree(releaseRadarDirectory) { include("**/*.mjs", "test/fixtures/**") })
    inputs.file(releaseRadarPolicy)
}

fun registerReleaseRadarTask(name: String, scope: String) = tasks.register<Exec>(name) {
    group = "verification"
    description = "Runs Sculk Release Radar in ${scope.replace('-', ' ')} scope; dry/read-only unless -PsculkReleaseRadarMode=apply is explicit."
    val suffix = if (scope == "all") "" else "-${scope}"
    commandLine(
        nodeCommand,
        releaseRadarDirectory.file("cli.mjs").asFile.absolutePath,
        "--workspace", rootDir.absolutePath,
        "--scope", scope,
        "--mode", releaseRadarMode.get(),
        "--json-report", "build/reports/sculk/release-radar$suffix.json",
        "--markdown-report", "build/reports/sculk/release-radar$suffix.md"
    )
    inputs.files(fileTree(releaseRadarDirectory) { include("**/*.mjs") })
    inputs.file(releaseRadarPolicy)
    outputs.upToDateWhen { false }
    doFirst {
        if (releaseRadarMode.get() !in setOf("dry-run", "apply")) {
            throw GradleException("sculkReleaseRadarMode must be 'dry-run' or 'apply'")
        }
    }
}

registerReleaseRadarTask("releaseRadar", "all")
registerReleaseRadarTask("releaseRadarToolchain", "toolchain")
registerReleaseRadarTask("releaseRadarDependencies", "dependencies")
registerReleaseRadarTask("releaseRadarActions", "actions")
registerReleaseRadarTask("releaseRadarMinecraft", "minecraft")
registerReleaseRadarTask("releaseRadarMinecraftStable", "minecraft-stable")
registerReleaseRadarTask("releaseRadarMinecraftPreview", "minecraft-preview")

val releaseArtifactChecksumManifest = layout.buildDirectory.file("distributions/release-artifacts.sha256")

val generateReleaseArtifactChecksums = tasks.register("generateReleaseArtifactChecksums") {
    group = "distribution"
    description = "Generates SHA-256 checksums for the public Sculk release artefacts."
    dependsOn(sourceAuditArchive, ":installer:distZip")
    inputs.files(sourceAuditArchive.flatMap { it.archiveFile }, installerDistribution)
    outputs.file(releaseArtifactChecksumManifest)

    doLast {
        val output = releaseArtifactChecksumManifest.get().asFile
        output.parentFile.mkdirs()
        val artifacts = listOf(
            sourceAuditArchive.get().archiveFile.get().asFile,
            installerDistribution.get().asFile
        ).sortedBy { it.relativeTo(rootDir).invariantSeparatorsPath }
        output.writeText(
            artifacts.joinToString("\n", postfix = "\n") { artifact ->
                "${sha256(artifact)}\t${artifact.relativeTo(rootDir).invariantSeparatorsPath}"
            },
            Charsets.UTF_8
        )
    }
}

val verifyReleaseArtifactChecksums = tasks.register("verifyReleaseArtifactChecksums") {
    group = "verification"
    description = "Recomputes and verifies every declared public release artefact SHA-256."
    dependsOn(generateReleaseArtifactChecksums)
    inputs.files(sourceAuditArchive.flatMap { it.archiveFile }, installerDistribution)
    inputs.file(releaseArtifactChecksumManifest)

    doLast {
        val expected = releaseArtifactChecksumManifest.get().asFile.readLines(Charsets.UTF_8)
            .filter(String::isNotBlank)
            .associate { line ->
                val fields = line.split('\t')
                if (fields.size != 2) {
                    throw GradleException("Malformed release artefact checksum row: $line")
                }
                fields[1] to fields[0]
            }
        val artifacts = listOf(
            sourceAuditArchive.get().archiveFile.get().asFile,
            installerDistribution.get().asFile
        )
        val actualPaths = artifacts.map { it.relativeTo(rootDir).invariantSeparatorsPath }.toSet()
        if (expected.keys != actualPaths) {
            throw GradleException(
                "Release artefact checksum paths differ: missing=${actualPaths - expected.keys}, extra=${expected.keys - actualPaths}"
            )
        }
        artifacts.forEach { artifact ->
            val path = artifact.relativeTo(rootDir).invariantSeparatorsPath
            val actual = sha256(artifact)
            if (expected.getValue(path) != actual) {
                throw GradleException("Release artefact SHA-256 mismatch for $path")
            }
        }
    }
}

val verifySculkVersionConsistency = tasks.register("verifySculkVersionConsistency") {
    group = "verification"
    description = "Verifies Sculk product version metadata across manifests and runtimes."

    val supportedCatalogues = files(
        "manifests/supported-versions.json",
        "manifests/validation-status.json"
    )
    val runtimeMetadata = fileTree("patches") {
        include("**/runtime.properties")
    }
    inputs.property("sculkVersion", sculkVersion)
    inputs.files(supportedCatalogues, runtimeMetadata)

    doLast {
        val contradictions = mutableListOf<String>()
        val jsonPattern = Regex("\\\"sculkVersion\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"")
        val propertyPattern = Regex("(?m)^sculkVersion\\s*=\\s*(\\S+)\\s*$")

        supportedCatalogues.files.sortedBy { it.path }.forEach { metadataFile ->
            jsonPattern.findAll(metadataFile.readText()).forEach { match ->
                val declared = match.groupValues[1]
                if (declared != sculkVersion) {
                    contradictions += "${metadataFile.relativeTo(rootDir)} declares $declared"
                }
            }
        }
        runtimeMetadata.files.sortedBy { it.path }.forEach { metadataFile ->
            val declared = propertyPattern.find(metadataFile.readText())?.groupValues?.get(1)
            if (declared == null) {
                contradictions += "${metadataFile.relativeTo(rootDir)} is missing sculkVersion"
            } else if (declared != sculkVersion) {
                contradictions += "${metadataFile.relativeTo(rootDir)} declares $declared"
            }
        }
        if (contradictions.isNotEmpty()) {
            throw GradleException(
                "Sculk version metadata contradicts sculkVersion=$sculkVersion:\n"
                    + contradictions.joinToString("\n")
            )
        }
    }
}

val verifyAssetsPackage = tasks.register<JavaExec>("verifyAssetsPackage") {
    group = "verification"
    description = "Validates assets.sculk in memory without reading private author inputs."
    dependsOn(":patcher:classes")
    classpath = project(":patcher").extensions.getByType<SourceSetContainer>().named("main").get().runtimeClasspath
    mainClass.set("io.sculk.patcher.assets.AssetsPackage")
    args("verify", rootDir.absolutePath)
}
tasks.named("sourceAuditArchive") { dependsOn(verifyAssetsPackage) }
project(":installer").tasks.matching { it.name in listOf("distZip", "installDist") }.configureEach {
    dependsOn(verifyAssetsPackage)
}

tasks.register<JavaExec>("packAssets") {
    group = "distribution"
    description = "Rebuilds the deterministic assets.sculk package from local .assets."
    dependsOn(":patcher:classes")
    classpath = project(":patcher").extensions.getByType<SourceSetContainer>().named("main").get().runtimeClasspath
    mainClass.set("io.sculk.patcher.assets.AssetsPackage")
    args("pack", rootDir.absolutePath)
}

fun registerWorkspaceHygieneTask(
    name: String,
    descriptionText: String,
    mode: String,
    apply: Boolean,
    reportFileName: String
) = tasks.register<JavaExec>(name) {
    group = "verification"
    description = descriptionText
    dependsOn(":patcher:classes")
    val patcherMain = project(":patcher").extensions
        .getByType<org.gradle.api.tasks.SourceSetContainer>()
        .named("main")
    classpath = patcherMain.get().runtimeClasspath
    mainClass.set("io.sculk.patcher.artifact.WorkspaceHygieneMain")
    args(
        "--workspace", rootDir.absolutePath,
        "--mode", mode,
        "--report", "build/reports/sculk/$reportFileName"
    )
    providers.gradleProperty("sculkRetainedRuntimeVersions").orNull
        ?.split(',')?.forEach { retainedVersion -> args("--retain-runtime-version", retainedVersion) }
    if (apply) {
        args("--apply")
    }
}

val purgeMinecraftArtifacts = registerWorkspaceHygieneTask(
    "purgeMinecraftArtifacts",
    "Lists Sculk-owned Minecraft artefacts, or removes them with -PsculkHygieneApply=true.",
    "purge",
    providers.gradleProperty("sculkHygieneApply").orNull == "true",
    "purge-minecraft-artifacts.json"
)

val verifyNoMinecraftArtifacts = registerWorkspaceHygieneTask(
    "verifyNoMinecraftArtifacts",
    "Fails when forbidden Minecraft binaries or generated runtimes remain in the workspace.",
    "verify",
    false,
    "verify-no-minecraft-artifacts.json"
)

val sculkHygieneMode = providers.gradleProperty("sculkHygieneMode")
    .orElse("dry-run")
    .map { it.lowercase() }
val workspaceHygiene = registerWorkspaceHygieneTask(
    "workspaceHygiene",
    "Recovers interrupted artefact sessions, purges owned artefacts, and verifies the workspace.",
    "hygiene",
    sculkHygieneMode.get() == "apply",
    "workspace-hygiene.json"
)
workspaceHygiene.configure {
    doFirst {
        if (sculkHygieneMode.get() !in setOf("dry-run", "apply")) {
            throw GradleException("sculkHygieneMode must be 'dry-run' or 'apply'")
        }
    }
}
verifyNoMinecraftArtifacts.configure {
    mustRunAfter(workspaceHygiene, purgeMinecraftArtifacts)
}

val verifyTargetParity = tasks.register<JavaExec>("verifyTargetParity") {
    group = "verification"
    description = "Verifies exact Minecraft adapters, stable capability parity, and explicit preview deltas."
    dependsOn(":patcher:classes")
    val patcherMain = project(":patcher").extensions
        .getByType<org.gradle.api.tasks.SourceSetContainer>()
        .named("main")
    classpath = patcherMain.get().runtimeClasspath
    mainClass.set("io.sculk.patcher.capability.TargetParityMain")
    args(
        rootDir.absolutePath,
        layout.buildDirectory.file("reports/sculk/minecraft-compatibility-matrix.json").get().asFile.absolutePath
    )
    inputs.file(file("manifests/supported-versions.json"))
    inputs.file(file("manifests/target-capabilities.json"))
    inputs.files(fileTree("patches") {
        include("**/patch-set.json", "**/adapter.json", "**/runtime.properties", "templates/**")
    })
    outputs.file(layout.buildDirectory.file("reports/sculk/minecraft-compatibility-matrix.json"))
}

tasks.register<JavaExec>("inspectShaderResource") {
    group = "help"
    description = "Inspects exact official shader resources through ephemeral artefact leases."
    dependsOn(":patcher:classes")
    val patcherMain = project(":patcher").extensions
        .getByType<org.gradle.api.tasks.SourceSetContainer>().named("main")
    classpath = patcherMain.get().runtimeClasspath
    mainClass.set("io.sculk.patcher.inspect.ShaderResourceInspectionMain")
    doFirst {
        args(rootDir.absolutePath,
            providers.gradleProperty("sculkInspectVersion").get(),
            providers.gradleProperty("sculkInspectShader").get())
    }
}

tasks.register<JavaExec>("exportRetainedServer") {
    group = "distribution"
    description = "Transactionally exports a verified retained SERVER through the legacy PowerShell tool."
    dependsOn(":installer:classes")
    val installerMain = project(":installer").extensions
        .getByType<org.gradle.api.tasks.SourceSetContainer>().named("main")
    classpath = installerMain.get().runtimeClasspath
    mainClass.set("io.sculk.installer.LegacyServerExportMain")
    doFirst {
        args(rootDir.absolutePath,
            providers.gradleProperty("sculkExportVersion").get(),
            providers.environmentVariable("SCULK_LEGACY_EXPORT_DIRECTORY").get(),
            providers.gradleProperty("sculkExportMemoryGb").get(),
            providers.gradleProperty("sculkExportAcceptEula").orElse("false").get())
    }
}

tasks.register<JavaExec>("serverSmoke") {
    group = "verification"
    description = "Runs an isolated diagnostic SERVER smoke; never creates publication evidence."
    dependsOn(":installer:classes")
    val installerMain = project(":installer").extensions
        .getByType<org.gradle.api.tasks.SourceSetContainer>().named("main")
    classpath = installerMain.get().runtimeClasspath
    mainClass.set("io.sculk.installer.ServerSmokeMain")
    doFirst {
        args(rootDir.absolutePath, providers.gradleProperty("sculkSmokeVersion").get(),
            providers.gradleProperty("sculkSmokeAcceptEula").orElse("false").get())
    }
}

tasks.register<JavaExec>("captureSmokeRuntime") {
    group = "verification"
    description = "Reads exact game JVM metadata and hashes without running a smoke test."
    dependsOn(":patcher:classes")
    val patcherMain = project(":patcher").extensions
        .getByType<org.gradle.api.tasks.SourceSetContainer>().named("main")
    classpath = patcherMain.get().runtimeClasspath
    mainClass.set("io.sculk.patcher.release.CaptureSmokeRuntimeMain")
    doFirst {
        args(providers.gradleProperty("sculkSmokeJavaHome").get(),
            providers.gradleProperty("sculkSmokeEvidenceSHA256").get())
    }
}

tasks.register<JavaExec>("printResolvedPatchContractHashes") {
    group = "help"
    description = "Prints canonical resolved patch-contract SHA-256 values for exact-adapter manifest bootstrapping."
    dependsOn(":patcher:classes")
    val patcherMain = project(":patcher").extensions
        .getByType<org.gradle.api.tasks.SourceSetContainer>()
        .named("main")
    classpath = patcherMain.get().runtimeClasspath
    mainClass.set("io.sculk.patcher.adapter.ResolvedPatchContractHashMain")
    args(rootDir.absolutePath)
}

val releaseReadiness = tasks.register<JavaExec>("releaseReadiness") {
    group = "verification"
    description = "Runs the publication-only Sculk release gate without changing product manifests."
    dependsOn(
        tasks.named("build"),
        ":installer:build",
        ":patcher:build",
        ":patcher:lowHeapArchiveTest",
        verifyReleaseArtifactChecksums,
        workspaceHygiene,
        verifyNoMinecraftArtifacts
    )
    val patcherMain = project(":patcher").extensions
        .getByType<org.gradle.api.tasks.SourceSetContainer>()
        .named("main")
    classpath = patcherMain.get().runtimeClasspath
    mainClass.set("io.sculk.patcher.release.RepositoryReleaseReadinessMain")
    args(
        "--workspace", rootDir.absolutePath,
        "--checksum-manifest", releaseArtifactChecksumManifest.get().asFile.relativeTo(rootDir).invariantSeparatorsPath,
        "--artifact", sourceAuditArchive.get().archiveFile.get().asFile.relativeTo(rootDir).invariantSeparatorsPath,
        "--artifact", installerDistribution.get().asFile.relativeTo(rootDir).invariantSeparatorsPath,
        "--report", "build/reports/sculk/release-readiness.json",
        "--full-build-passed",
        "--tests-passed",
        "--java25-runtime-gate-passed",
        "--deterministic-packaging-passed",
        "--workspace-hygiene-passed",
        "--source-revision", providers.environmentVariable("GITHUB_SHA").orElse("development-local").get(),
        "--require", "public-distribution"
    )
}

val localOperabilityReadiness = tasks.register<JavaExec>("localOperabilityReadiness") {
    group = "verification"
    description = "Verifies local Sculk build operability independently of publication approvals."
    dependsOn(
        tasks.named("build"),
        ":installer:build",
        ":patcher:build",
        ":patcher:lowHeapArchiveTest",
        verifyReleaseArtifactChecksums,
        workspaceHygiene,
        verifyNoMinecraftArtifacts
    )
    val patcherMain = project(":patcher").extensions
        .getByType<org.gradle.api.tasks.SourceSetContainer>()
        .named("main")
    classpath = patcherMain.get().runtimeClasspath
    mainClass.set("io.sculk.patcher.release.RepositoryReleaseReadinessMain")
    args(
        "--workspace", rootDir.absolutePath,
        "--checksum-manifest", releaseArtifactChecksumManifest.get().asFile.relativeTo(rootDir).invariantSeparatorsPath,
        "--artifact", sourceAuditArchive.get().archiveFile.get().asFile.relativeTo(rootDir).invariantSeparatorsPath,
        "--artifact", installerDistribution.get().asFile.relativeTo(rootDir).invariantSeparatorsPath,
        "--report", "build/reports/sculk/local-operability-readiness.json",
        "--full-build-passed",
        "--tests-passed",
        "--java25-runtime-gate-passed",
        "--deterministic-packaging-passed",
        "--workspace-hygiene-passed",
        "--source-revision", providers.environmentVariable("GITHUB_SHA").orElse("development-local").get(),
        "--require", "local-operability"
    )
}

tasks.named("check") {
    dependsOn(
        releaseRadarTest,
        repositoryToolsTest,
        verifyGradleWrapperIntegrity,
        verifySculkVersionConsistency,
        verifyJavaToolchain,
        verifySourceAuditArchive,
        verifyNoMinecraftArtifacts,
        verifyTargetParity
    )
    dependsOn(subprojects.map { it.tasks.named("check") })
}

for ((taskName, operation) in mapOf(
    "prepareGuiResourcePacks" to "align",
    "verifyGuiResourcePacks" to "verify",
    "verifyLocalRuntimeGuiMatrix" to "runtimes"
)) {
    tasks.register<JavaExec>(taskName) {
        group = "verification"
        description = "Checks exact GUI resource-pack formats or aligns each pack to its own runtime ($operation)."
        dependsOn(":patcher:classes")
        classpath = project(":patcher").extensions.getByType<SourceSetContainer>().named("main").get().runtimeClasspath
        mainClass.set("io.sculk.patcher.launcher.GuiResourcePackMatrixMain")
        args(operation, rootDir.absolutePath)
        providers.gradleProperty("sculkGuiPackVersion").orNull?.let { args(it) }
    }
}

tasks.register<Exec>("prepareValidationEnvironment") {
    group = "verification"
    description = "Creates isolated CLIENT/SERVER validation directories and commands in the OS temporary directory."
    commandLine(nodeCommand, "tools/validation/prepare-environment.mjs", rootDir.absolutePath,
        providers.gradleProperty("sculkValidationVersion").orElse("").get())
}

tasks.register("isolatedValidation") {
    group = "verification"
    description = "Runs fixture-only regression checks and bounded-heap archive/image verification."
    dependsOn("check", ":patcher:lowHeapArchiveTest", ":patcher:lowHeapImageTest")
}
