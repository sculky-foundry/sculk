plugins {
    java
}

dependencies {
    implementation("com.fasterxml.jackson.core:jackson-core:2.22.3")
    testImplementation("org.junit.jupiter:junit-jupiter:5.14.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.14.4")
}

val generatedVersionResources = layout.buildDirectory.dir("generated/resources/sculkVersion")
val generateSculkVersionProperties = tasks.register<WriteProperties>("generateSculkVersionProperties") {
    destinationFile = generatedVersionResources.map {
        it.file("META-INF/sculk/build.properties").asFile
    }
    property("sculkVersion", project.version.toString())
}

sourceSets.main {
    resources.srcDir(generatedVersionResources)
}

sourceSets.test {
    java.srcDir(rootProject.file("overlays/shared-logical-server/src/main/java"))
    java.srcDir(rootProject.file("overlays/shared-logical-server-minecraft/src/main/java"))
    java.srcDir(rootProject.file("overlays/shared-server/src/main/java"))
    java.srcDir(rootProject.file("overlays/shared-integrated-server/src/main/java"))
    java.srcDir(rootProject.file("overlays/shared-client-core/src/main/java"))
}

tasks.named<ProcessResources>("processResources") {
    dependsOn(generateSculkVersionProperties)
}

tasks.named<Jar>("jar") {
    archiveBaseName.set("sculk-patcher")
    archiveVersion.set("")
}

tasks.register("runTests") {
    group = "verification"
    description = "Compatibility alias for the no-network JUnit patcher suite."
    dependsOn(tasks.named("test"))
}

tasks.register<JavaExec>("logicalServerPriorityBenchmark") {
    group = "verification"
    description = "Measures the detached logical-server chunk priority-ranking stage without asserting timing thresholds."
    dependsOn(tasks.named("testClasses"))
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("io.sculk.overlay.logicalserver.runtime.SculkLogicalServerChunkPriorityBenchmark")
    args(rootProject.layout.buildDirectory.file("reports/sculk/logical-server-priority-benchmark.json").get().asFile.absolutePath)
}

tasks.register<JavaExec>("meshTaskQueueBenchmark") {
    group = "verification"
    description = "Measures the client mesh task-selection stage without asserting timing thresholds."
    dependsOn(tasks.named("testClasses"))
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("io.sculk.overlay.client.mesh.SculkMeshTaskQueueBenchmark")
    args(rootProject.layout.buildDirectory.file("reports/sculk/mesh-task-queue-benchmark.json").get().asFile.absolutePath)
}

tasks.register<JavaExec>("lowHeapArchiveTest") {
    group = "verification"
    description = "Exercises large root and nested archives with a hard 512 MiB heap limit."
    dependsOn(tasks.named("testClasses"))
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("io.sculk.patcher.patch.ArchiveLowHeapProbe")
    maxHeapSize = "512m"
    args(layout.buildDirectory.dir("tmp/low-heap-archive-test").get().asFile.absolutePath)
}

tasks.named<Test>("test") {
    useJUnitPlatform()
    workingDir = rootProject.projectDir
    maxParallelForks = 1
    failOnNoDiscoveredTests = true
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

val lowHeapImageTest = tasks.register<JavaExec>("lowHeapImageTest") {
    group = "verification"
    description = "Rejects oversized PNGs before decoding under a hard 64 MiB heap limit."
    dependsOn(tasks.named("testClasses"))
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("io.sculk.patcher.assets.PNGDecodeBudgetJUnitTest")
    maxHeapSize = "64m"
}

tasks.named("check") { dependsOn(lowHeapImageTest) }
