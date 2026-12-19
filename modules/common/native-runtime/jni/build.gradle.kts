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

import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.kotlinConvention)
}

dependencies {
    implementation(projects.nativeRuntimeApi)
    implementation(libs.kotlin.stdlib)
    testImplementation(kotlin("test"))
}

val nativeOs =
    when {
        System.getProperty("os.name").trim().lowercase(Locale.ROOT).startsWith("linux") -> "linux"
        System.getProperty("os.name").trim().lowercase(Locale.ROOT).startsWith("windows") -> "windows"
        System.getProperty("os.name").trim().lowercase(Locale.ROOT).startsWith("mac") -> "macos"
        else -> error("unsupported native build operating system: ${System.getProperty("os.name")}")
    }
val nativeArch =
    when (System.getProperty("os.arch").trim().lowercase(Locale.ROOT)) {
        "amd64", "x86_64" -> "x86_64"
        "arm64", "aarch64" -> "aarch64"
        else -> error("unsupported native build architecture: ${System.getProperty("os.arch")}")
    }
val nativeFilename =
    when (nativeOs) {
        "linux" -> "libcompukter_jni.so"
        "windows" -> "compukter_jni.dll"
        "macos" -> "libcompukter_jni.dylib"
        else -> error("unreachable native build operating system: $nativeOs")
    }
val nativeResourcePath = "META-INF/natives/$nativeOs/$nativeArch/$nativeFilename"
val compukterJniLibrary = rootProject.file(".toolchain/build/cargo/compukter-jni/release/$nativeFilename")
val generatedDevelopmentNativeResources = layout.buildDirectory.dir("generated/native-resources")
val generatedReleaseNativeResources = layout.buildDirectory.dir("generated/release-native-resources")
val runtimeBundleDirectory = run {
    val repositoryRoot = rootProject.projectDir
    providers.gradleProperty("compukterRuntimeBundleDir").map { path ->
        File(path).let { if (it.isAbsolute) it else repositoryRoot.resolve(path) }
    }
}
val releaseRuntimeRequested = requestsUniversalReleaseBuild(gradle)
val compukterVmRoot = rootProject.file("host/compukter-vm")
val runtimeBundleContract = rootProject.runtimeBundleContractProvider()
val downloadedRuntimeBundleDirectory = run {
    val runtimeCacheRoot = rootProject.gradle.gradleUserHomeDir.resolve("caches/compukters/runtime")
    runtimeBundleContract.map { runtimeCacheRoot.resolve(it.runtimeVersion) }
}
val selectedReleaseRuntimeBundleDirectory = runtimeBundleDirectory.orElse(downloadedRuntimeBundleDirectory)
val shellArtifact = project(":compiler-k2").layout.buildDirectory.file("generated/conformance/standalone-shell.cpkt")
val exceptionsArtifact = project(":compiler-k2").layout.buildDirectory.file("generated/conformance/exceptions.cpkt")

val preparePackagedCompukterJni =
    tasks.register<Sync>("preparePackagedCompukterJni") {
        description = "Copies the current-host Compukter JNI library into its stable classpath resource."
        dependsOn(rootProject.tasks.named("cargoBuildCompukterJni"))
        inputs.property("nativeOs", nativeOs)
        inputs.property("nativeArch", nativeArch)
        inputs.file(compukterJniLibrary)
        into(generatedDevelopmentNativeResources)
        from(compukterJniLibrary) {
            into("META-INF/natives/$nativeOs/$nativeArch")
        }
    }

val preparePackagedReleaseRuntime =
    tasks.register<PrepareReleaseRuntime>("preparePackagedReleaseRuntime") {
        description = "Validates the dual-transport Runtime bundles and stages their Linux and Windows JNI libraries."
        group = "build"
        dependsOn(rootProject.tasks.named("downloadCompukterRuntimeBundles"))
        inputs.dir(selectedReleaseRuntimeBundleDirectory)
        inputs.property("runtimeVersion", runtimeBundleContract.map(RuntimeBundleContract::runtimeVersion))
        inputs.property("runtimeVmCommit", runtimeBundleContract.map(RuntimeBundleContract::vmCommit))
        inputs.property("runtimeAbi", runtimeBundleContract.map(RuntimeBundleContract::ffiAbi))
        contract.set(runtimeBundleContract)
        bundleDirectory.set(layout.dir(selectedReleaseRuntimeBundleDirectory))
        nativeResources.set(generatedReleaseNativeResources)
        transport.set(RuntimeTransport.JNI)
    }

val releaseRuntimeMode = runtimeBundleDirectory.isPresent || releaseRuntimeRequested
val selectedNativeResources =
    if (releaseRuntimeMode) generatedReleaseNativeResources else generatedDevelopmentNativeResources
val selectedNativePreparation =
    if (releaseRuntimeMode) preparePackagedReleaseRuntime else preparePackagedCompukterJni

sourceSets.main {
    resources.srcDir(selectedNativeResources)
}

tasks.processResources {
    dependsOn(selectedNativePreparation)
}

tasks.test {
    filter.excludeTestsMatching("ru.lazyhat.compukters.lang.runtime.integration.*")
    filter.excludeTestsMatching("ru.lazyhat.compukters.lang.runtime.vm.JniNativeEntryPointIntegrationTest")
    filter.excludeTestsMatching("ru.lazyhat.compukters.lang.runtime.vm.JniExperimentalFleetIntegrationTest")
}

val nativeIntegrationTest =
    tasks.register<Test>("nativeIntegrationTest") {
        description = "Runs Java 21 Kotlin-to-JNI-to-Rust Compukter VM integration tests."
        group = "verification"
        dependsOn(rootProject.tasks.named("cargoBuildCompukterJni"), ":compiler-k2:generateShellArtifact")
        useJUnitPlatform()
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath = sourceSets.test.get().runtimeClasspath
        filter.includeTestsMatching("ru.lazyhat.compukters.lang.runtime.integration.JniBridgeIntegrationTest")
        filter.includeTestsMatching("ru.lazyhat.compukters.lang.runtime.integration.JniCheckpointIntegrationTest")
        filter.includeTestsMatching("ru.lazyhat.compukters.lang.runtime.vm.JniNativeEntryPointIntegrationTest")
        inputs.file(compukterJniLibrary)
        inputs.file(shellArtifact)
        dependsOn(":compiler-k2:generateExceptionsConformanceArtifact")
        inputs.file(exceptionsArtifact)
        systemProperty("compukter.jni.library", compukterJniLibrary.absolutePath)
        systemProperty("compukters.shell.artifact", shellArtifact.get().asFile.absolutePath)
        systemProperty("compukters.exceptions.artifact", exceptionsArtifact.get().asFile.absolutePath)
    }

val packagedNativeIntegrationTest =
    tasks.register<Test>("packagedNativeIntegrationTest") {
        description = "Extracts the packaged current-host JNI library and executes a VM fixture in a fresh JVM."
        group = "verification"
        dependsOn(selectedNativePreparation, ":compiler-k2:generateShellArtifact")
        useJUnitPlatform()
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath = sourceSets.test.get().runtimeClasspath
        filter.includeTestsMatching("ru.lazyhat.compukters.lang.runtime.integration.PackagedJniRuntimeIntegrationTest")
        inputs.file(shellArtifact)
        systemProperty("compukters.shell.artifact", shellArtifact.get().asFile.absolutePath)
    }

val runtimeJar = tasks.named<Jar>("jar")
val verifyNativeRuntimeJarResource =
    tasks.register("verifyNativeRuntimeJarResource") {
        description = "Checks that the JNI runtime jar contains exactly the selected native resources."
        group = "verification"
        dependsOn(runtimeJar)
        inputs.file(runtimeJar.flatMap { it.archiveFile })
        val expectedNativeResources = expectedNativeResources(releaseRuntimeMode, nativeResourcePath, RuntimeTransport.JNI)
        inputs.property("expectedNativeResources", expectedNativeResources)
        val actionRuntimeJar = runtimeJar.flatMap { it.archiveFile }
        doLast {
            val archive = actionRuntimeJar.get().asFile
            val nativeEntries =
                ZipFile(archive).use { zip ->
                    zip
                        .entries()
                        .asSequence()
                        .filterNot { it.isDirectory }
                        .map { it.name }
                        .filter { it.startsWith("META-INF/natives/") }
                        .toList()
                }
            check(nativeEntries.sorted() == expectedNativeResources) {
                "expected $expectedNativeResources in ${archive.name}, found $nativeEntries"
            }
        }
    }

tasks.check {
    dependsOn(nativeIntegrationTest, packagedNativeIntegrationTest, verifyNativeRuntimeJarResource)
}

tasks.register("verifyNativeRuntime") {
    description = "Runs JVM, explicit JNI, packaged JNI, and native resource verification."
    group = "verification"
    dependsOn(tasks.test, nativeIntegrationTest, packagedNativeIntegrationTest, verifyNativeRuntimeJarResource)
}


val experimentalJniDirectory = rootProject.file(".toolchain/build/cargo/compukter-jni-experimental")
val experimentalJniLibrary = experimentalJniDirectory.resolve("release/$nativeFilename")
val buildExperimentalFleetJni = tasks.register<Exec>("buildExperimentalFleetJni") {
    workingDir(compukterVmRoot)
    environment("CARGO_TARGET_DIR", experimentalJniDirectory.absolutePath)
    commandLine("cargo", "build", "--locked", "--offline", "--release", "-p", "compukter-jni", "--features", "experimental-fleet-scheduler")
}
tasks.register<Test>("experimentalFleetIntegrationTest") {
    group = "verification"
    dependsOn(buildExperimentalFleetJni, ":compiler-k2:generateShellArtifact")
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("ru.lazyhat.compukters.lang.runtime.vm.JniExperimentalFleetIntegrationTest")
    inputs.file(experimentalJniLibrary)
    inputs.file(shellArtifact)
    val hostRequestFixture = compukterVmRoot.resolve("tests/fixtures/fleet-host-request.cpkt")
    inputs.file(hostRequestFixture)
    val compilerSourceFixture = compukterVmRoot.resolve("tests/fixtures/fleet-compiler-source.cpkt")
    val compilerFixture = compukterVmRoot.resolve("tests/fixtures/fleet-compiler.cpkt")
    val timerFixture = compukterVmRoot.resolve("tests/fixtures/fleet-timer.cpkt")
    val terminalFixture = compukterVmRoot.resolve("tests/fixtures/fleet-terminal.cpkt")
    val redstoneInputFixture = compukterVmRoot.resolve("tests/fixtures/fleet-redstone-input.cpkt")
    val redstoneOutputFixture = compukterVmRoot.resolve("tests/fixtures/fleet-redstone-output.cpkt")
    inputs.file(compilerSourceFixture)
    inputs.file(compilerFixture)
    inputs.file(timerFixture)
    inputs.file(terminalFixture)
    inputs.file(redstoneInputFixture)
    inputs.file(redstoneOutputFixture)
    systemProperty("compukter.jni.library", experimentalJniLibrary.absolutePath)
    systemProperty("compukters.shell.artifact", shellArtifact.get().asFile.absolutePath)
    systemProperty("compukters.fleet.host.fixture", hostRequestFixture.absolutePath)
    systemProperty("compukters.fleet.compiler.source.fixture", compilerSourceFixture.absolutePath)
    systemProperty("compukters.fleet.compiler.fixture", compilerFixture.absolutePath)
    systemProperty("compukters.fleet.timer.fixture", timerFixture.absolutePath)
    systemProperty("compukters.fleet.terminal.fixture", terminalFixture.absolutePath)
    systemProperty("compukters.fleet.redstone.input.fixture", redstoneInputFixture.absolutePath)
    systemProperty("compukters.fleet.redstone.output.fixture", redstoneOutputFixture.absolutePath)
}
