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

import dev.architectury.loom.forge.minecraft.MinecraftPatchedProvider
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    java
    id("dev.architectury.loom")
}

group = "ru.lazyhat.compukters.development"
version = "development"
java { toolchain.languageVersion.set(JavaLanguageVersion.of(21)) }
repositories {
    mavenCentral()
    maven("https://maven.architectury.dev/")
    maven("https://maven.fabricmc.net/")
    maven("https://maven.neoforged.net/releases/")
    maven("https://maven.parchmentmc.org/")
    maven("https://api.modrinth.com/maven")
    maven("https://maven.createmod.net")
    maven("https://maven.ithundxr.dev/snapshots")
}
apply(from = "../sable/gradle/sable-libraries.gradle.kts")
apply(from = "gradle/aeronautics-libraries.gradle.kts")
apply(from = "gradle/client-mods.gradle.kts")
val aeronauticsLibraries = files(configurations.named("aeronauticsNestedMods"))
val physicsMods = configurations.create("physicsMods") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}
val sableLibraries = files(configurations.named("sableNestedMods"))
val veilLibraries = files(configurations.named("sableRuntimeLibraries"))

val baseMod = files(rootProject.file("../../modules/minecraft/v1_21_1/v1_21_1-neoforge/build/devlibs/compukters-development-mod.jar"))
    .builtBy(gradle.includedBuild("Compukters").task(":v1_21_1-neoforge:developmentModJar"))
val addonMods = mapOf(
    "create" to "compukters-create",
    "createaddition" to "compukters-createaddition",
    "sable" to "compukters-sable",
    "propulsion" to "compukters-propulsion",
    "cosmonautics" to "compukters-cosmonautics",
).mapValues { (directory, buildName) ->
    files(rootProject.file("../$directory/build/devlibs/$buildName-development-mod.jar"))
        .builtBy(gradle.includedBuild(buildName).task(":developmentModJar"))
}
val addonGameTestMods = mapOf(
    "create" to "compukters-create",
    "createaddition" to "compukters-createaddition",
    "sable" to "compukters-sable",
    "propulsion" to "compukters-propulsion",
).mapValues { (directory, buildName) ->
    files(rootProject.file("../$directory/build/devlibs/$buildName-gametest-mod.jar"))
        .builtBy(gradle.includedBuild(buildName).task(":developmentGameTestModJar"))
}
val gameTest by sourceSets.creating
// Select complete test archives instead of loading duplicate copies of each addon.
gameTest.compileClasspath += sourceSets.main.get().compileClasspath + sourceSets.main.get().output
val normalAddonPaths = addonMods.values.map { it.singleFile.absolutePath }.toSet()
// Cosmonautics ticks its Deep Space dimension, which the vanilla GameTest server does not create.
// Capture the paths as a local lambda argument so the deferred filter does not retain the Gradle script.
gameTest.runtimeClasspath = normalAddonPaths.let { excludedPaths ->
    sourceSets.main.get().runtimeClasspath.filter {
        it.absolutePath !in excludedPaths && !it.name.startsWith("create-cosmonatics-")
    } + files(addonGameTestMods.values) + gameTest.output
}

dependencies {
    minecraft("net.minecraft:minecraft:1.21.1")
    mappings(loom.layered {
        officialMojangMappings()
        parchment("org.parchmentmc.data:parchment-1.21.1:2024.11.17@zip")
    })
    neoForge("net.neoforged:neoforge:21.1.268")
    runtimeOnly(baseMod)
    add(gameTest.implementationConfigurationName, baseMod)
    addonMods.values.forEach { runtimeOnly(it) }
    physicsMods("maven.modrinth:create-aeronautics:demX2roU")
    physicsMods("maven.modrinth:create-propulsion-simulated:wejNGLcX")
    physicsMods("maven.modrinth:create-cosmonatics:ra9FEsE4")
    modRuntimeOnly(files(physicsMods))
    modRuntimeOnly(aeronauticsLibraries)
    modImplementation("maven.modrinth:sable:vmXpTRHT")
    modImplementation(sableLibraries)
    forgeRuntimeLibrary(veilLibraries)
    modImplementation("com.simibubi.create:create-1.21.1:6.0.10-280:slim") { isTransitive = false }
    modRuntimeOnly("maven.modrinth:createaddition:hsjVajlP") { isTransitive = false }
    modRuntimeOnly("maven.modrinth:create-connected:nu0SRAzo") { isTransitive = false }
    modRuntimeOnly("net.createmod.ponder:ponder-neoforge:1.0.82+mc1.21.1")
    modRuntimeOnly("dev.engine-room.flywheel:flywheel-neoforge-1.21.1:1.0.6")
    modImplementation("com.tterrag.registrate:Registrate:MC1.21-1.3.0+67")
    listOf(
        "org.jetbrains.kotlin:kotlin-stdlib:2.4.10",
        "io.github.oshai:kotlin-logging-jvm:8.0.7",
        "org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.11.0",
        "org.tukaani:xz:1.13",
    ).forEach { forgeRuntimeLibrary(it) { isTransitive = false } }
    testImplementation("org.junit.jupiter:junit-jupiter-api:6.1.3")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
}
tasks.test { useJUnitPlatform() }
loom {
    mods { maybeCreate("compukters_addons_dev").sourceSet("main") }
    runs {
        named("client") { runDir("run/client"); ideConfigGenerated(true); programArgs("--username", "DevA") }
        named("server") { runDir("run/server"); ideConfigGenerated(true) }
        register("gameTestServer") {
            server()
            source(gameTest)
            environment("gametestserver")
            forgeTemplate("gameTestServer")
            runDir("run/gameTestServer")
            property("neoforge.enabledGameTestNamespaces", "minecraft")
            ideConfigGenerated(true)
            mods {
                maybeCreate("compukters_addons_dev").sourceSet("main")
                maybeCreate("compukters_addons_dev").sourceSet(gameTest)
            }
        }
    }
}
// Loom 1.17 resolves mod configurations when constructing decompiler tasks. Create them
// under this project's configuration lock before composite-build IDE task discovery.
afterEvaluate {
    afterEvaluate {
        tasks.names.filter { it.startsWith("genSourcesWith") }.forEach { tasks.named(it).get() }
    }
}
// Connector compares Fabric mixins against the unpatched Mojang-mapped Minecraft jar.
// Resolve the path during configuration, after Loom has prepared its providers.
afterEvaluate {
    val cleanMinecraft = MinecraftPatchedProvider.get(project).minecraftIntermediateJar.toAbsolutePath().toString()
    loom.runs.configureEach {
        property("connector.clean.path", cleanMinecraft)
    }
}

// This is a run/test composition, never a distributable umbrella mod.
tasks.jar { enabled = false }
val verifyDevelopmentMods = tasks.register("verifyDevelopmentMods") {
    group = "verification"
    dependsOn(baseMod, addonMods.values)
    inputs.files(baseMod, addonMods.values)
    val selectedBaseMod = baseMod
    val selectedAddonMods = addonMods.toMap()
    doLast {
        selectedAddonMods.forEach { (id, archive) ->
            ZipFile(archive.singleFile).use { zip ->
                val metadata = checkNotNull(zip.getEntry("META-INF/neoforge.mods.toml"))
                val text = zip.getInputStream(metadata).bufferedReader().use { it.readText() }
                check(text.contains("modId=\"compukters_$id\"")) { "incorrect addon archive for $id" }
                val other = selectedAddonMods.keys - id
                check(zip.entries().asSequence().none { entry ->
                    other.any { entry.name.startsWith("ru/lazyhat/compukters/integration/$it/") }
                }) {
                    "addon implementations must remain independent"
                }
            }
        }
        check(selectedBaseMod.singleFile.isFile) { "base development mod is missing" }
    }
}
val physicsIds = setOf("aeronautics_bundled", "aeronautics", "offroad", "simulated", "createpropulsion")
fun registerPhysicsVerification(name: String, archives: FileCollection, expectedIds: Set<String>) =
    tasks.register(name) {
        group = "verification"
        description = "Verifies the exact physics mod set for the selected development runtime."
        inputs.files(archives)
        inputs.property("expectedModIds", expectedIds)
        doLast {
            val ids = archives.files.flatMap { archive ->
                ZipFile(archive).use { zip ->
                    val metadata = checkNotNull(zip.getEntry("META-INF/neoforge.mods.toml"))
                    val text = zip.getInputStream(metadata).bufferedReader().use { it.readText() }
                    val mods = text.split(Regex("(?m)^\\[\\[")).filter { it.startsWith("mods]]") }
                    check(mods.isNotEmpty()) { "no mod entries in ${archive.name}" }
                    mods.map { section ->
                        checkNotNull(Regex("""(?m)^\s*modId\s*=\s*["']([^"']+)["']""").find(section)) { "modId missing in ${archive.name}: $section" }.groupValues[1]
                    }
                }
            }
            check(ids.size == ids.toSet().size) { "duplicate physics mod IDs: $ids" }
            check(ids.toSet() == expectedIds) { "incorrect physics runtime: $ids; expected $expectedIds" }
            this.logger.lifecycle("$name: ${ids.sorted().joinToString()}")
        }
    }
val verifyPhysicsMods = registerPhysicsVerification(
    "verifyPhysicsMods", files(physicsMods, aeronauticsLibraries), physicsIds + setOf("rocketnautics", "dimensional_sable"),
)
val verifyGameTestPhysicsMods = registerPhysicsVerification(
    "verifyGameTestPhysicsMods",
    files(physicsMods, aeronauticsLibraries).filter { !it.name.startsWith("create-cosmonatics-") },
    physicsIds,
)
val verifyGameTestClasspath = tasks.register("verifyGameTestClasspath") {
    group = "verification"
    val selectedClasspath = gameTest.runtimeClasspath
    dependsOn(selectedClasspath)
    inputs.files(selectedClasspath)
    doLast {
        selectedClasspath.files.filter { it.extension == "jar" }.forEach { archive ->
            ZipFile(archive).use { zip ->
                zip.getEntry("META-INF/neoforge.mods.toml")?.let { metadata ->
                    val text = zip.getInputStream(metadata).bufferedReader().use { it.readText() }
                    val modIds = text.split(Regex("(?m)^\\[\\[")).filter { it.startsWith("mods]]") }.map { section ->
                        checkNotNull(Regex("""(?m)^\s*modId\s*=\s*["']([^"']+)["']""").find(section)) { "modId missing in ${archive.name}: $section" }.groupValues[1]
                    }
                    check(modIds.none { it in setOf("rocketnautics", "dimensional_sable", "compukters_cosmonautics") }) {
                        "Cosmonautics requires dimensions unavailable in vanilla GameTest worlds: ${archive.name}"
                    }
                }
            }
        }
    }
}
tasks.named("check") { dependsOn(verifyDevelopmentMods, verifyPhysicsMods, verifyGameTestPhysicsMods, verifyGameTestClasspath, gameTest.classesTaskName) }
tasks.register("verifyAddons") {
    group = "verification"
    dependsOn(verifyDevelopmentMods, verifyPhysicsMods, verifyGameTestPhysicsMods, verifyGameTestClasspath)
    dependsOn(gradle.includedBuild("compukters-create").task(":check"))
    dependsOn(gradle.includedBuild("compukters-createaddition").task(":check"))
    dependsOn(gradle.includedBuild("compukters-sable").task(":check"))
    dependsOn(gradle.includedBuild("compukters-propulsion").task(":check"))
    dependsOn(gradle.includedBuild("compukters-cosmonautics").task(":check"))
}

tasks.configureEach {
    if (name == "runClient" || name == "runServer") dependsOn(verifyPhysicsMods)
    if (name == "runGameTestServer") dependsOn(addonGameTestMods.values, verifyGameTestPhysicsMods, verifyGameTestClasspath)
}

// A mod-loading failure can exit with status zero before any GameTest runs.
val addonTestReport = layout.projectDirectory.file("run/gameTestServer/addon-tests.xml").asFile
tasks.named("runGameTestServer") {
    val report = addonTestReport
    doFirst {
        if (report.exists()) check(report.delete()) { "Cannot clear previous report: $report" }
    }
    doLast {
        check(report.isFile) { "Missing addon GameTest report. Check the NeoForge startup log." }
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(report)
        val count = document.getElementsByTagName("testcase").length
        check(count > 0 && listOf("failure", "error", "skipped").all { document.getElementsByTagName(it).length == 0 }) {
            "Incomplete addon GameTests: $report"
        }
        logger.lifecycle("Verified $count addon GameTests")
    }
}

listOf(false, true).forEach { release ->
    tasks.register<Sync>(if (release) "collectReleaseDistributionJars" else "collectDistributionJars") {
        group = "compukters distribution"
        description = "Collects ${if (release) "downloaded universal release" else "locally built Runtime"} mod and addon JARs into dist/."
        duplicatesStrategy = DuplicatesStrategy.FAIL
        outputs.upToDateWhen { false }
        val mods = files(layout.projectDirectory.dir("../../build/distribution"))
            .builtBy(gradle.includedBuild("Compukters").task(
                if (release) ":stageReleaseDistributionModJars" else ":stageDistributionModJars",
            ))
        from(mods)
        val distributionAddons = listOf("create", "createaddition", "sable", "propulsion") +
            if (release) emptyList() else listOf("cosmonautics")
        distributionAddons.forEach { addon ->
            val archives = files(layout.projectDirectory.dir("../$addon/build/distribution"))
                .builtBy(gradle.includedBuild("compukters-$addon").task(":stageDistributionJar"))
            from(archives) { into("1.21.1") }
        }
        into(layout.projectDirectory.dir("../../dist"))
    }
}
