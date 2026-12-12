import java.util.zip.ZipFile

plugins {
    application
}

dependencies {
    implementation(project(":patcher"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.14.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.14.4")
}

application {
    mainClass.set("io.sculk.installer.SculkInstaller")
    applicationName = "sculk-installer"
}

@Suppress("UNCHECKED_CAST")
val canonicalSourcePaths = rootProject.extra["sculkCanonicalSourcePaths"] as Provider<List<String>>
val runtimeInputDirectories = listOf("manifests", "patches", "overlays")

fun isInstallerInput(path: String): Boolean =
    path.split('/').none { it.startsWith(".") && it != ".gitkeep" }

val installerSourcePaths = canonicalSourcePaths.map { paths ->
    paths.filter { path ->
        isInstallerInput(path) && runtimeInputDirectories.any { path.startsWith("$it/") }
    }
}

tasks.named<Jar>("jar") {
    archiveBaseName.set("sculk-installer")
    archiveVersion.set("")
}

distributions {
    main {
        distributionBaseName.set("sculk-installer")
        contents {
            exclude { element ->
                element.relativePath.segments.any { it.startsWith(".") && it != ".gitkeep" }
            }
            for (directory in runtimeInputDirectories) {
                val sourceTree = installerSourcePaths.map { paths ->
                    val inputs = paths.filter { it.startsWith("$directory/") }
                        .map { it.removePrefix("$directory/") }.toSet()
                    require(inputs.isNotEmpty()) { "Installer source inventory is empty for $directory" }
                    rootProject.fileTree(directory) {
                        include { element -> element.isDirectory || element.relativePath.pathString in inputs }
                    }
                }
                from(sourceTree) {
                    into(directory)
                    if (directory == "patches") {
                        exclude("client/*/font/MinecraftFive-Regular.ttf")
                        exclude("client/*/font/MinecraftFive-Bold.ttf")
                        exclude("client/*/menu-theme/**")
                        exclude("client/*/resource-pack/**")
                    }
                }
            }
            from(rootProject.file("assets.sculk"))
            from(rootProject.file("LICENSE")) {
                into("licenses")
            }
            from(rootProject.file("THIRD-PARTY-NOTICES.md")) {
                into("licenses")
            }
        }
    }
}

val verifyInstallerDistribution = tasks.register("verifyInstallerDistribution") {
    group = "verification"
    description = "Verifies that the installer ZIP contains its Sculk-owned runtime inputs."
    dependsOn(tasks.named("distZip"))

    val distribution = tasks.named<Zip>("distZip").flatMap { it.archiveFile }
    inputs.file(distribution)

    doLast {
        val requiredSuffixes = setOf(
            "/bin/sculk-installer.bat",
            "/manifests/supported-versions.json",
            "/manifests/target-capabilities.json",
            "/patches/templates/client-bootstrap.json",
            "/patches/templates/server-bootstrap.json",
            "/overlays/shared-client/src/main/java/io/sculk/overlay/client/runtime/SculkClientRuntimeBootstrap.java",
            "/overlays/shared-integrated-server/src/main/java/io/sculk/overlay/integrated/runtime/SculkIntegratedServerRuntimeBootstrap.java",
            "/overlays/shared-server/src/main/java/io/sculk/overlay/server/SculkServerStartupBootstrap.java",
            "/assets.sculk"
        )
        ZipFile(distribution.get().asFile).use { zip ->
            val names = zip.entries().asSequence().filterNot { it.isDirectory }.map { it.name }.toSet()
            val expectedInputs = installerSourcePaths.get().toSet()
            val actualInputs = names.map { it.substringAfter('/') }.filter { path ->
                runtimeInputDirectories.any { path.startsWith("$it/") }
            }.toSet()
            if (actualInputs != expectedInputs) {
                throw GradleException(
                    "Installer runtime inputs differ from the canonical source inventory: " +
                        "missing=${(expectedInputs - actualInputs).sorted()}, " +
                        "unexpected=${(actualInputs - expectedInputs).sorted()}"
                )
            }
            if (names.any { it.contains("/.assets/") || it.contains("/assets/") }) {
                throw GradleException("Installer distribution must contain assets.sculk, not loose assets")
            }
            val privateInputs = names.filter { name ->
                name.split('/').any { it.startsWith(".") && it != ".gitkeep" }
                    || Regex("/patches/client/[^/]+/(menu-theme|resource-pack)/").containsMatchIn(name)
                    || Regex("/patches/client/[^/]+/font/MinecraftFive-(Regular|Bold)\\.ttf$").containsMatchIn(name)
            }
            if (privateInputs.isNotEmpty()) {
                throw GradleException("Installer distribution contains local author inputs: ${privateInputs.sorted()}")
            }
            val missing = requiredSuffixes.filter { suffix -> names.none { it.endsWith(suffix) } }
            if (missing.isNotEmpty()) {
                throw GradleException("Installer distribution is missing required payload entries: ${missing.sorted()}")
            }
        }
    }
}

tasks.named("check") {
    dependsOn(verifyInstallerDistribution)
}

tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
}

tasks.named<Test>("test") {
    useJUnitPlatform()
    maxParallelForks = 1
    failOnNoDiscoveredTests = true
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
