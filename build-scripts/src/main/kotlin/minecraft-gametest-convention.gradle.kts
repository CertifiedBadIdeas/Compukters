/*
 * The Compukters Developers
 *
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import net.fabricmc.loom.api.LoomGradleExtensionAPI

plugins {
    id("kotlin-convention")
}

val gameTest by sourceSets.creating
val commonProject = project(":${name.removeSuffix("-neoforge")}-common")
val redstoneConformanceArtifact = project(":compiler-k2").layout.buildDirectory.file("generated/conformance/redstone.cpkt")
val soundConformanceArtifact = project(":compiler-k2").layout.buildDirectory.file("generated/conformance/sound.cpkt")
val graphicalDisplayArtifact = project(":compiler-k2").layout.buildDirectory.file("generated/conformance/graphical-display.cpkt")
val displayConformanceArtifact = project(":compiler-k2").layout.buildDirectory.file("generated/conformance/display.cpkt")

kotlin.target.compilations.named(gameTest.name) {
    associateWith(kotlin.target.compilations.getByName("main"))
}

tasks.named<ProcessResources>(gameTest.processResourcesTaskName) {
    for (example in listOf("door", "remote-door/gate", "remote-door/button", "counter")) {
        from(rootProject.file("examples/$example/src/main.kt")) {
            into("fixtures")
            rename { example.substringAfterLast('/') + ".kt" }
        }
    }
    dependsOn(":compiler-k2:generateRedstoneConformanceArtifact")
    dependsOn(":compiler-k2:generateDroneDockConformanceArtifact")
    from(project(":compiler-k2").layout.buildDirectory.file("generated/conformance/drone-dock.cpkt")) { into("fixtures") }
    dependsOn(":compiler-k2:generateRedstonePortConformanceArtifact")
    from(project(":compiler-k2").layout.buildDirectory.file("generated/conformance/redstone-port.cpkt")) { into("fixtures") }
    dependsOn(":compiler-k2:generateKeyboardConformanceArtifact")
    from(project(":compiler-k2").layout.buildDirectory.file("generated/conformance/keyboard.cpkt")) { into("fixtures") }
    dependsOn(":compiler-k2:generateSoundConformanceArtifact")
    dependsOn(":compiler-k2:generateDisplayConformanceArtifact")
    dependsOn(":compiler-k2:generateNetworkConformanceArtifacts")
    from(project(":compiler-k2").layout.buildDirectory.dir("generated/conformance/network")) { into("fixtures") }
    dependsOn(":compiler-k2:generateGraphicalDisplayConformanceArtifact")
    from(graphicalDisplayArtifact) { into("fixtures") }
    from(project(":compiler-k2").layout.buildDirectory.file("generated/conformance/graphical-display-hibernation.cpkt")) { into("fixtures") }
    from(redstoneConformanceArtifact) { into("fixtures") }
    from(soundConformanceArtifact) { into("fixtures") }
    from(displayConformanceArtifact) { into("fixtures") }
    listOf(
        "filesystem-write.cpkt",
        "filesystem-write-alternate.cpkt",
        "filesystem-compilation-source.cpkt",
        "filesystem-read.cpkt",
        "process-terminal-child.cpkt",
        "process-copy-executable.cpkt",
    ).forEach { fixture ->
        from(rootProject.layout.projectDirectory.file("host/compukter-vm/tests/fixtures/$fixture")) {
            into("fixtures")
        }
    }
}

configurations[gameTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[gameTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())
gameTest.compileClasspath += sourceSets.main.get().compileClasspath + sourceSets.main.get().output
gameTest.runtimeClasspath += sourceSets.main.get().runtimeClasspath + sourceSets.main.get().output

dependencies {
    add(gameTest.implementationConfigurationName, sourceSets.main.get().output)
    add(gameTest.implementationConfigurationName, commonProject)
}

tasks.named("check") {
    dependsOn(gameTest.classesTaskName)
}

val loom = extensions.getByType<LoomGradleExtensionAPI>()
val buildContext = buildContext()
loom.runs.register("gameTestServer") {
    server()
    source(gameTest)
    environment("gametestserver")
    forgeTemplate("gameTestServer")
    runDir("run/gameTestServer")
    property("neoforge.enabledGameTestNamespaces", "compukters")
    ideConfigGenerated(true)
    val memoryPopulation = providers.gradleProperty("compuktersMemoryProbePopulation").orNull
    if (memoryPopulation != null && buildContext.versionKey == "v261") {
        require(memoryPopulation.toInt() in 1..4096) { "Memory probe population must be in 1..4096" }
        val directory = providers.gradleProperty("compuktersMemoryProbeDirectory").get()
        require(file(directory).isAbsolute) { "Memory probe directory must be absolute" }
        val admission = providers.gradleProperty("compuktersMemoryProbeAdmission").getOrElse("gradual")
        require(admission in setOf("gradual", "burst")) { "Memory probe admission must be gradual or burst" }
        property("compukters.memoryProbe.admission", admission)
        property("compukters.memoryProbe.population", memoryPopulation)
        property("compukters.memoryProbe.directory", directory)
        runDir("$directory/server")
        vmArgs("-Xms256m", "-Xmx2g", "-XX:+UseSerialGC", "-XX:NativeMemoryTracking=summary")
    }
    if (buildContext.versionKey == "v261") {
        vmArgs("--enable-native-access=ALL-UNNAMED", "--illegal-native-access=deny")
    }
    mods {
        maybeCreate("main").apply {
            sourceSet("main")
            sourceSet("main", commonProject.path)
            sourceSet(gameTest.name)
        }
    }
}

tasks.configureEach {
    if (name == "runGameTestServer") {
        dependsOn(gameTest.classesTaskName)
    }
}

val verifyGameTestRunIsolation =
    tasks.register("verifyGameTestRunIsolation") {
        group = "verification"
        description = "Checks that GameTest classes are visible only to the GameTest run."
        val gameTestOutput = objects.fileCollection().from(gameTest.output)
        val runNames = listOf("client", "client2", "client3", "server", "gameTestServer")
        val runModFiles = runNames.associateWith { runName ->
            val run = loom.runs.named(runName).get()
            val mods = if (run.mods.isEmpty()) loom.mods else run.mods
            objects.fileCollection().from(mods.map { it.modFiles })
        }
        inputs.files(gameTestOutput, runModFiles.values)
        doLast {
            val gameTestFiles = gameTestOutput.files.map(File::getCanonicalFile).toSet()
            runModFiles.filterKeys { it != "gameTestServer" }.forEach { (runName, files) ->
                val leaked = files.files.map(File::getCanonicalFile).toSet().intersect(gameTestFiles)
                check(leaked.isEmpty()) { "GameTest output leaked into $runName: $leaked" }
            }
            check(runModFiles.getValue("gameTestServer").files.map(File::getCanonicalFile).toSet().intersect(gameTestFiles).isNotEmpty()) {
                "GameTest output is missing from gameTestServer"
            }
        }
    }

tasks.named("check") {
    dependsOn(verifyGameTestRunIsolation)
}
