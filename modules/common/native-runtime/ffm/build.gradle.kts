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
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipFile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinConvention)
}

dependencies {
    implementation(projects.nativeRuntimeApi)
    implementation(libs.kotlin.stdlib)
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(25)
    compilerOptions.jvmTarget.set(JvmTarget.JVM_25)
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

tasks.test {
    filter.excludeTestsMatching("ru.lazyhat.compukters.lang.runtime.integration.*")
    filter.excludeTestsMatching("ru.lazyhat.compukters.lang.runtime.vm.FfmExperimentalFleetIntegrationTest")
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
        "linux" -> "libcompukter_ffi.so"
        "windows" -> "compukter_ffi.dll"
        "macos" -> "libcompukter_ffi.dylib"
        else -> error("unreachable native build operating system: $nativeOs")
    }
val nativeResourcePath = "META-INF/natives/$nativeOs/$nativeArch/$nativeFilename"
val compukterFfiLibrary = rootProject.file(".toolchain/build/cargo/compukter-ffi/release/$nativeFilename")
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
val blockingCallArtifact = project(":compiler-k2").layout.buildDirectory.file("generated/conformance/blocking-call.cpkt")
val exceptionsArtifact = project(":compiler-k2").layout.buildDirectory.file("generated/conformance/exceptions.cpkt")

val preparePackagedCompukterFfi =
    tasks.register<Sync>("preparePackagedCompukterFfi") {
        description = "Copies the current-host Compukter FFM library into its stable classpath resource."
        dependsOn(rootProject.tasks.named("cargoBuildCompukterFfi"), ":compiler-k2:generateShellArtifact")
        inputs.property("nativeOs", nativeOs)
        inputs.property("nativeArch", nativeArch)
        inputs.file(compukterFfiLibrary)
        into(generatedDevelopmentNativeResources)
        from(compukterFfiLibrary) {
            into("META-INF/natives/$nativeOs/$nativeArch")
        }
    }

val downloadCompukterRuntimeBundles = rootProject.tasks.named("downloadCompukterRuntimeBundles")

val preparePackagedReleaseRuntime =
    tasks.register<PrepareReleaseRuntime>("preparePackagedReleaseRuntime") {
        description = "Validates and stages the pinned Linux and Windows Runtime release bundles."
        group = "build"
        dependsOn(downloadCompukterRuntimeBundles)
        inputs.dir(selectedReleaseRuntimeBundleDirectory)
        inputs.property("runtimeVersion", runtimeBundleContract.map(RuntimeBundleContract::runtimeVersion))
        inputs.property("runtimeVmCommit", runtimeBundleContract.map(RuntimeBundleContract::vmCommit))
        inputs.property("runtimeAbi", runtimeBundleContract.map(RuntimeBundleContract::ffiAbi))
        contract.set(runtimeBundleContract)
        bundleDirectory.set(layout.dir(selectedReleaseRuntimeBundleDirectory))
        nativeResources.set(generatedReleaseNativeResources)
        transport.set(RuntimeTransport.FFI)
    }

val releaseRuntimeMode = runtimeBundleDirectory.isPresent || releaseRuntimeRequested
val selectedNativeResources =
    if (releaseRuntimeMode) generatedReleaseNativeResources else generatedDevelopmentNativeResources
val selectedNativePreparation =
    if (releaseRuntimeMode) preparePackagedReleaseRuntime else preparePackagedCompukterFfi

sourceSets.main {
    resources.srcDir(selectedNativeResources)
}

tasks.processResources {
    dependsOn(selectedNativePreparation)
}

val nativeIntegrationTest =
    tasks.register<Test>("nativeIntegrationTest") {
        description = "Runs Kotlin-to-FFM-to-Rust Compukter VM integration tests."
        group = "verification"
        dependsOn(
            rootProject.tasks.named("cargoBuildCompukterFfi"),
            ":compiler-k2:generateShellArtifact",
            ":compiler-k2:generateBlockingCallConformanceArtifact",
        )
        useJUnitPlatform()
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath = sourceSets.test.get().runtimeClasspath
        filter.includeTestsMatching("ru.lazyhat.compukters.lang.runtime.integration.*")
        inputs.file(compukterFfiLibrary)
        inputs.file(shellArtifact)
        inputs.file(blockingCallArtifact)
        dependsOn(":compiler-k2:generateExceptionsConformanceArtifact")
        inputs.file(exceptionsArtifact)
        jvmArgs("--enable-native-access=ALL-UNNAMED", "--illegal-native-access=deny")
        systemProperty("compukter.ffi.library", compukterFfiLibrary.absolutePath)
        systemProperty("compukters.shell.artifact", shellArtifact.get().asFile.absolutePath)
        systemProperty("compukters.blocking-call.artifact", blockingCallArtifact.get().asFile.absolutePath)
        systemProperty("compukters.exceptions.artifact", exceptionsArtifact.get().asFile.absolutePath)
    }

val packagedNativeIntegrationTest =
    tasks.register<Test>("packagedNativeIntegrationTest") {
        description = "Extracts the packaged current-host FFM library and runs the terminal fixture in a fresh JVM."
        group = "verification"
        dependsOn(selectedNativePreparation, ":compiler-k2:generateShellArtifact")
        useJUnitPlatform()
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath = sourceSets.test.get().runtimeClasspath
        filter.includeTestsMatching("ru.lazyhat.compukters.lang.runtime.integration.PackagedFfmRuntimeIntegrationTest")
        inputs.file(shellArtifact)
        jvmArgs("--enable-native-access=ALL-UNNAMED", "--illegal-native-access=deny")
        systemProperty("compukters.shell.artifact", shellArtifact.get().asFile.absolutePath)
    }

val runtimeJar = tasks.named<Jar>("jar")
val verifyNativeRuntimeJarResource =
    tasks.register("verifyNativeRuntimeJarResource") {
        description = "Checks that native-runtime.jar contains exactly the selected FFM resources."
        group = "verification"
        dependsOn(runtimeJar)
        inputs.file(runtimeJar.flatMap { it.archiveFile })
        val expectedNativeResources = expectedNativeResources(releaseRuntimeMode, nativeResourcePath, RuntimeTransport.FFI)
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
    description = "Runs JVM, explicit FFM, packaged FFM, and native resource verification."
    group = "verification"
    dependsOn(tasks.test, nativeIntegrationTest, packagedNativeIntegrationTest, verifyNativeRuntimeJarResource)
}

val experimentalFfiDirectory = rootProject.file(".toolchain/build/cargo/compukter-ffi-experimental")
val experimentalFfiLibrary = experimentalFfiDirectory.resolve("release/$nativeFilename")
val buildExperimentalFleetFfi = tasks.register<Exec>("buildExperimentalFleetFfi") {
    workingDir(compukterVmRoot)
    environment("CARGO_TARGET_DIR", experimentalFfiDirectory.absolutePath)
    commandLine("cargo", "build", "--locked", "--offline", "--release", "-p", "compukter-ffi", "--features", "experimental-fleet-scheduler")
}
tasks.register<Test>("experimentalFleetIntegrationTest") {
    group = "verification"
    dependsOn(buildExperimentalFleetFfi, ":compiler-k2:generateShellArtifact")
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("ru.lazyhat.compukters.lang.runtime.vm.FfmExperimentalFleetIntegrationTest")
    val timerFixture = compukterVmRoot.resolve("tests/fixtures/fleet-timer.cpkt")
    val hostFixture = compukterVmRoot.resolve("tests/fixtures/fleet-host-request.cpkt")
    val terminalFixture = compukterVmRoot.resolve("tests/fixtures/fleet-terminal.cpkt")
    val redstoneInputFixture = compukterVmRoot.resolve("tests/fixtures/fleet-redstone-input.cpkt")
    val redstoneOutputFixture = compukterVmRoot.resolve("tests/fixtures/fleet-redstone-output.cpkt")
    inputs.file(redstoneInputFixture)
    inputs.file(redstoneOutputFixture)
    inputs.file(terminalFixture)
    val compilerFixture = compukterVmRoot.resolve("tests/fixtures/fleet-compiler.cpkt")
    val compilerSourceFixture = compukterVmRoot.resolve("tests/fixtures/fleet-compiler-source.cpkt")
    inputs.file(compilerFixture)
    inputs.file(compilerSourceFixture)
    inputs.file(shellArtifact)
    inputs.file(hostFixture)
    inputs.file(experimentalFfiLibrary)
    inputs.file(timerFixture)
    jvmArgs("--enable-native-access=ALL-UNNAMED", "--illegal-native-access=deny")
    systemProperty("compukter.ffi.library", experimentalFfiLibrary.absolutePath)
    systemProperty("compukters.fleet.timer.fixture", timerFixture.absolutePath)
    systemProperty("compukters.fleet.host.fixture", hostFixture.absolutePath)
    systemProperty("compukters.fleet.terminal.fixture", terminalFixture.absolutePath)
    systemProperty("compukters.fleet.redstone.input.fixture", redstoneInputFixture.absolutePath)
    systemProperty("compukters.fleet.redstone.output.fixture", redstoneOutputFixture.absolutePath)
    systemProperty("compukters.fleet.compiler.fixture", compilerFixture.absolutePath)
    systemProperty("compukters.fleet.compiler.source.fixture", compilerSourceFixture.absolutePath)
    systemProperty("compukters.shell.artifact", shellArtifact.get().asFile.absolutePath)
}
