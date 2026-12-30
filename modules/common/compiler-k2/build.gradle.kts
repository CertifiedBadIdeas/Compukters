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

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    application
    alias(libs.plugins.kotlinConvention)
}

dependencies {
    implementation(projects.addonGuestApi)
    implementation(projects.compilerK2Engine)
    implementation(projects.compilerClient)
    implementation(projects.compilerArtifact)
    implementation(libs.kotlin.stdlib)
    implementation(libs.kotlin.compiler)
    testImplementation(projects.ideCore)
    testImplementation(kotlin("test"))
}

val compuktersPlatformBundle = configurations.create("compuktersPlatformBundle") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val guestPlatformSources = configurations.create("guestPlatformSources") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val addonGuestApiFixtureBundle = configurations.create("addonGuestApiFixtureBundle") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    add(
        compuktersPlatformBundle.name,
        project(path = ":guest-platform", configuration = "compuktersPlatformBundle"),
    )
    add(guestPlatformSources.name, project(path = ":guest-platform")) {
        isTransitive = false
    }
    add(
        addonGuestApiFixtureBundle.name,
        project(path = ":addon-guest-api-fixture", configuration = "addonGuestApiBundle"),
    )
}

tasks.processResources {
    from(compuktersPlatformBundle) {
        into("compukters-platform")
        rename { "compukters-platform.cpb" }
    }
}

application {
    mainClass = "ru.lazyhat.compukters.compiler.worker.server.CompilerWorkerMainKt"
}

tasks.withType<Jar>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val workerRuntimeClasspath = configurations.create("workerRuntimeClasspath") {
    isCanBeConsumed = false
    isCanBeResolved = true
    extendsFrom(configurations.implementation.get(), configurations.runtimeOnly.get())
    listOf(
        "org.jetbrains" to "annotations",
        "org.jetbrains.kotlin" to "kotlin-build-tools-api",
        "org.jetbrains.kotlin" to "kotlin-reflect",
        "org.jetbrains.kotlin" to "kotlin-script-runtime",
        "org.checkerframework" to "checker-qual",
        "com.google.errorprone" to "error_prone_annotations",
    ).forEach { (group, module) -> exclude(group = group, module = module) }
}

val workerPayloadDirectory = layout.buildDirectory.dir("worker-payload/content")
val pinnedKotlinVersion = libs.versions.kotlin.asProvider().get()
val platformBundleFile = compuktersPlatformBundle.elements.map { files -> files.single().asFile }

val prepareCompilerWorkerPayload = tasks.register<Sync>("prepareCompilerWorkerPayload") {
    dependsOn(tasks.jar)
    inputs.file(platformBundleFile)
    into(workerPayloadDirectory)
    duplicatesStrategy = DuplicatesStrategy.FAIL
    from(tasks.jar) {
        into("lib")
    }
    from(workerRuntimeClasspath) {
        into("lib")
    }
    from(guestPlatformSources) {
        into("lib")
    }
    from(rootProject.layout.projectDirectory.file("licenses/project/Apache-2.0.txt")) {
        into("META-INF/licenses")
        rename { "Compukters-Apache-2.0.txt" }
    }
    from(rootProject.layout.projectDirectory.file("NOTICE")) {
        into("META-INF")
        rename { "NOTICE.txt" }
    }
    from(rootProject.layout.projectDirectory.file("THIRD-PARTY-NOTICES.md")) {
        into("META-INF")
    }
    from(rootProject.layout.projectDirectory.dir("licenses/kotlin/v$pinnedKotlinVersion")) {
        into("META-INF/licenses/kotlin/v$pinnedKotlinVersion")
    }
    listOf("jna-5.19.1-PROVENANCE.txt", "jna-5.19.1-libffi-MIT.txt").forEach { filename ->
        from(rootProject.layout.projectDirectory.file("licenses/jvm/$filename")) {
            into("META-INF/licenses/jvm")
        }
    }
    from(rootProject.layout.projectDirectory.file("licenses/distribution-components.tsv")) {
        into("META-INF/licenses")
    }

    val payloadDirectory = workerPayloadDirectory
    val platformFile = platformBundleFile
    val compilerVersion = pinnedKotlinVersion
    val workerMainClass = application.mainClass.get()
    doLast {
        val root = payloadDirectory.get().asFile.toPath()
        val libraryDirectory = root.resolve("lib")
        val files =
            Files.list(libraryDirectory).use { paths ->
                paths.sorted().map { path ->
                    val bytes = Files.readAllBytes(path)
                    Triple("lib/${path.fileName}", bytes.size.toLong(), MessageDigest.getInstance("SHA-256").digest(bytes))
                }.toList()
            }
        val payloadDigest = MessageDigest.getInstance("SHA-256")
        fun digestField(value: String) {
            val bytes = value.toByteArray()
            payloadDigest.update(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(bytes.size).array())
            payloadDigest.update(bytes)
        }
        val platformBytes = Files.readAllBytes(platformFile.get().toPath())
        check(platformBytes.size >= 40) { "Compukters platform bundle is truncated" }
        check(platformBytes.copyOfRange(0, 4).contentEquals("CPBF".encodeToByteArray())) {
            "invalid Compukters platform bundle magic"
        }
        val platformAbi =
            platformBytes
                .copyOfRange(8, 40)
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val identityProperties =
            sortedMapOf(
                "artifactWriter" to "1",
                "codegenAbi" to "1",
                "compiler" to compilerVersion,
                "language" to "2.4",
                "platformAbi" to platformAbi,
            )
        payloadDigest.update("Compukters worker payload v1\u0000".toByteArray())
        payloadDigest.update(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(1).array())
        digestField("compiler")
        identityProperties.forEach { (name, value) ->
            digestField(name)
            digestField(value)
        }
        digestField(workerMainClass)
        files.forEach { (path, size, hash) ->
            digestField(path)
            payloadDigest.update(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(size).array())
            payloadDigest.update(hash)
        }
        val payloadHash = payloadDigest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val manifest =
            buildString {
                appendLine("format=1")
                appendLine("kind=compiler")
                identityProperties.forEach { (name, value) -> appendLine("identity.$name=$value") }
                appendLine("mainClass=$workerMainClass")
                appendLine("payloadSha256=$payloadHash")
                files.forEach { (path, size, hash) ->
                    append("file=").append(path).append('\t').append(size).append('\t')
                    appendLine(hash.joinToString("") { "%02x".format(it.toInt() and 0xff) })
                }
            }
        Files.writeString(root.resolve("worker.payload"), manifest)
    }
}

val compilerWorkerPayloadContent = configurations.create("compilerWorkerPayloadContent") {
    isCanBeConsumed = true
    isCanBeResolved = false
    description = "Prepared compiler worker payload directory for tooling bundle assembly."
}
artifacts.add(compilerWorkerPayloadContent.name, workerPayloadDirectory) {
    builtBy(prepareCompilerWorkerPayload)
}

val compilerWorkerPayload = tasks.register<Zip>("compilerWorkerPayload") {
    dependsOn(prepareCompilerWorkerPayload)
    from(workerPayloadDirectory)
    archiveFileName = "compiler-k2-worker.zip"
    destinationDirectory = layout.buildDirectory.dir("distributions")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val verifyCompilerWorkerLicenses =
    tasks.register("verifyCompilerWorkerLicenses") {
        description = "Checks licenses and the library inventory in the packaged compiler worker."
        group = "verification"
        dependsOn(compilerWorkerPayload)
        inputs.file(compilerWorkerPayload.flatMap { it.archiveFile })
        inputs.file(rootProject.layout.projectDirectory.file("licenses/distribution-components.tsv"))
        val actionCompilerWorkerPayload = compilerWorkerPayload.flatMap { it.archiveFile }
        val inventoryFile = rootProject.file("licenses/distribution-components.tsv")
        doLast {
            val archive = actionCompilerWorkerPayload.get().asFile
            val entries =
                ZipFile(archive).use { zip ->
                    zip.entries().asSequence().filterNot { it.isDirectory }.map { it.name }.toList()
                }
            listOf(
                "META-INF/licenses/Compukters-Apache-2.0.txt",
                "META-INF/NOTICE.txt",
                "META-INF/THIRD-PARTY-NOTICES.md",
            ).forEach { required ->
                check(entries.count { it == required } == 1) {
                    "expected exactly one $required in ${archive.name}"
                }
            }

            val inventory = inventoryFile
            check(inventory.isFile) { "distribution component inventory is missing: $inventory" }
            val expectedExternal =
                inventory
                    .readLines()
                    .drop(1)
                    .filter { it.isNotBlank() }
                    .map { it.split('\t') }
                    .filter { it[0] == "jvm-worker" }
                    .map { (_, component, version, _) -> "$component-$version.jar" }
                    .sorted()
            val projectPrefixes =
                listOf(
                    "addon-guest-api-",
                    "compiler-artifact-",
                    "compiler-client-",
                    "compiler-k2-",
                    "compiler-k2-engine-",
                    "guest-platform-",
                    "platform-bundle-",
                    "platform-k2-",
                    "project-files-",
                    "worker-client-",
                )
            val actualExternal =
                entries
                    .filter { it.startsWith("lib/") && it.endsWith(".jar") }
                    .map { it.removePrefix("lib/") }
                    .filterNot { name -> projectPrefixes.any(name::startsWith) }
                    .sorted()
            check(actualExternal == expectedExternal) {
                "compiler worker library inventory mismatch: expected $expectedExternal, found $actualExternal"
            }
        }
    }

tasks.named("check") {
    dependsOn(verifyCompilerWorkerLicenses)
}

val workerJar = tasks.jar.flatMap { it.archiveFile }

tasks.withType<Test>().configureEach {
    systemProperty("compukters.repository.root", rootProject.projectDir.absolutePath)
}

tasks.test {
    inputs.files(rootProject.file("examples/hello/greeting.kt"), rootProject.file("examples/hello/main.kt"))
    inputs.dir(rootProject.layout.projectDirectory.dir("examples/inventory-report/src"))
    dependsOn(tasks.jar)
    filter.excludeTestsMatching("ru.lazyhat.compukters.compiler.worker.integration.*")
    filter.excludeTestsMatching("*example compiles against the actual addon bundle*")
    filter.excludeTestsMatching("*installed addon APIs with repeated device names compile together*")
    inputs.file(workerJar)
    inputs.files(addonGuestApiFixtureBundle)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.addonGuestApiFixture", addonGuestApiFixtureBundle.singleFile.absolutePath)
}

val kotlinSubsetConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-subset.cpkt")
val textStdlibConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-text-stdlib.cpkt")
val namedCallsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-named-calls.cpkt")
val blockingCallConformanceArtifact = layout.buildDirectory.file("generated/conformance/blocking-call.cpkt")
val transparentCallConformanceArtifact = layout.buildDirectory.file("generated/conformance/transparent-call.cpkt")
val tasksConformanceArtifact = layout.buildDirectory.file("generated/conformance/tasks.cpkt")
val timerConformanceArtifact = layout.buildDirectory.file("generated/conformance/timer.cpkt")
val whenConformanceArtifact = layout.buildDirectory.file("generated/conformance/when.cpkt")
val exceptionsConformanceArtifact = layout.buildDirectory.file("generated/conformance/exceptions.cpkt")
val argvConformanceArtifact = layout.buildDirectory.file("generated/conformance/argv.cpkt")
val platformScalarConformanceArtifact = layout.buildDirectory.file("generated/conformance/platform-scalar.cpkt")
val redstoneConformanceArtifact = layout.buildDirectory.file("generated/conformance/redstone.cpkt")
val soundConformanceArtifact = layout.buildDirectory.file("generated/conformance/sound.cpkt")
val displayConformanceArtifact = layout.buildDirectory.file("generated/conformance/display.cpkt")
val intLoopsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-int-loops.cpkt")
val intArrayConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-int-array.cpkt")
val referenceArrayConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-reference-array.cpkt")
val nullableReferencesConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-nullable-references.cpkt")
val longConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-long.cpkt")
val genericFunctionsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-generic-functions.cpkt")
val genericCellConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-generic-cell.cpkt")
val genericInterfaceConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-generic-interface.cpkt")
val providerDefaultsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-provider-defaults.cpkt")
val strictFirstConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-strict-first.cpkt")
val singletonProvidersConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-singleton-providers.cpkt")
val addonProvidersConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-addon-providers.cpkt")
val listConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-list.cpkt")
val listAnyConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-list-any.cpkt")
val mutableListConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-mutable-list.cpkt")
val filterNotNullConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-filter-not-null.cpkt")
val filterConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-filter.cpkt")
val destinationConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-destination.cpkt")
val mapNotNullConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-map-not-null.cpkt")
val mapConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-map.cpkt")
val scopeConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-scope.cpkt")
val foldConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-fold.cpkt")
val collectionSelectionConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-collection-selection.cpkt")
val nullableCollectionsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-nullable-collections.cpkt")
val listAnyQuotaConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-list-any-quota.cpkt")
val listBoundsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-list-bounds.cpkt")
val listQuotaConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-list-quota.cpkt")
val genericLibraryConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-generic-library.cpkt")
val doubleArrayConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-double-array.cpkt")
val doubleConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-double.cpkt")
val floatConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-float.cpkt")
val stringCompareConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-string-compare.cpkt")
val scalarCompareConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-scalar-compare.cpkt")
val dispatchConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-dispatch.cpkt")
val objectModelConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-object-model.cpkt")
val propertyAccessorsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-property-accessors.cpkt")
val abstractPropertiesConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-abstract-properties.cpkt")
val interfaceDefaultsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-interface-defaults.cpkt")
val interfaceSuperConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-interface-super.cpkt")
val classInitializationConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-class-initialization.cpkt")
val constructorDefaultsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-constructor-defaults.cpkt")
val adaptedConstructorsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-adapted-constructors.cpkt")
val mutableFieldsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-mutable-fields.cpkt")
val functionValuesConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-function-values.cpkt")
val bootArtifact = layout.buildDirectory.file("generated/system/boot.cpkt")
val shellArtifact = layout.buildDirectory.file("generated/system/shell.cpkt")
val kotlincArtifact = layout.buildDirectory.file("generated/system/kotlinc.cpkt")
val cmatrixArtifact = layout.buildDirectory.file("generated/system/cmatrix.cpkt")
val editArtifact = layout.buildDirectory.file("generated/system/edit.cpkt")
val vmbenchArtifact = layout.buildDirectory.file("generated/system/vmbench.cpkt")
val vmbenchAgentArtifact = layout.buildDirectory.file("generated/system/vmbench-agent.cpkt")

val generateKotlinSubsetConformanceArtifact = tasks.register<Test>("generateKotlinSubsetConformanceArtifact") {
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*primitive char array lowers deterministically for exact utf16 materialization*")
    inputs.file(workerJar)
    outputs.file(kotlinSubsetConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.kotlinSubsetArtifact", kotlinSubsetConformanceArtifact.get().asFile.absolutePath)
}

val generateNamedCallsConformanceArtifact = tasks.register<Test>("generateNamedCallsConformanceArtifact") {
    description = "Compiles same-named Guest and intrinsic calls for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*same-named guest calls preserve their resolved targets for vm conformance*")
    inputs.file(workerJar)
    outputs.file(namedCallsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.namedCallsArtifact", namedCallsConformanceArtifact.get().asFile.absolutePath)
}

val generateDispatchConformanceArtifact = tasks.register<Test>("generateDispatchConformanceArtifact") {
    description = "Compiles Guest class and interface dispatch for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*guest instance methods lower with deterministic owners flags and method ranges*")
    inputs.file(workerJar)
    outputs.file(dispatchConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.dispatchArtifact", dispatchConformanceArtifact.get().asFile.absolutePath)
}

val enumEntriesConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-enum-entries.cpkt")
val generateEnumEntriesConformanceArtifact = tasks.register<Test>("generateEnumEntriesConformanceArtifact") {
    description = "Compiles immutable enum entries for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*enum entries*")
    inputs.file(workerJar)
    inputs.files(addonGuestApiFixtureBundle)
    systemProperty("compukters.addonGuestApiFixture", addonGuestApiFixtureBundle.singleFile.absolutePath)
    outputs.file(enumEntriesConformanceArtifact)
    outputs.file(enumEntriesConformanceArtifact.map { "${it.asFile.absolutePath}.enum-only.cpkt" })
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.enumEntriesArtifact", enumEntriesConformanceArtifact.get().asFile.absolutePath)
}

val generateObjectModelConformanceArtifact = tasks.register<Test>("generateObjectModelConformanceArtifact") {
    description = "Compiles sealed, data, and enum Guest objects for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*guest object subset lowers sealed results data values enum identity and type branches*")
    inputs.file(workerJar)
    outputs.file(objectModelConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.objectArtifact", objectModelConformanceArtifact.get().asFile.absolutePath)
}

val generatePropertyAccessorsConformanceArtifact = tasks.register<Test>("generatePropertyAccessorsConformanceArtifact") {
    description = "Compiles Guest class property accessors for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*computed and custom class accessors lower with backing fields and override dispatch*")
    inputs.file(workerJar)
    outputs.file(propertyAccessorsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.propertyAccessorsArtifact", propertyAccessorsConformanceArtifact.get().asFile.absolutePath)
}

val generateAbstractPropertiesConformanceArtifact = tasks.register<Test>("generateAbstractPropertiesConformanceArtifact") {
    description = "Compiles abstract Guest class and interface properties for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*abstract class and interface properties lower to dispatched accessors without fields*")
    inputs.file(workerJar)
    outputs.file(abstractPropertiesConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.abstractPropertiesArtifact", abstractPropertiesConformanceArtifact.get().asFile.absolutePath)
}

val generateInterfaceDefaultsConformanceArtifact = tasks.register<Test>("generateInterfaceDefaultsConformanceArtifact") {
    description = "Compiles Guest interface default methods and accessors for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*interface defaults lower to methods and computed accessors*")
    inputs.file(workerJar)
    outputs.file(interfaceDefaultsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.interfaceDefaultsArtifact", interfaceDefaultsConformanceArtifact.get().asFile.absolutePath)
}

val generateInterfaceSuperConformanceArtifact = tasks.register<Test>("generateInterfaceSuperConformanceArtifact") {
    description = "Compiles qualified Guest interface super calls for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*qualified interface super calls use direct default bodies*")
    inputs.file(workerJar)
    outputs.file(interfaceSuperConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.interfaceSuperArtifact", interfaceSuperConformanceArtifact.get().asFile.absolutePath)
}

val generateClassInitializationConformanceArtifact = tasks.register<Test>("generateClassInitializationConformanceArtifact") {
    description = "Compiles Guest class initialization for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*class body properties and init blocks lower in construction order*")
    inputs.file(workerJar)
    outputs.file(classInitializationConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.classInitializationArtifact", classInitializationConformanceArtifact.get().asFile.absolutePath)
}

val generateConstructorDefaultsConformanceArtifact = tasks.register<Test>("generateConstructorDefaultsConformanceArtifact") {
    description = "Compiles Guest primary constructor defaults for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*primary constructor defaults preserve argument order and earlier parameters*")
    inputs.file(workerJar)
    outputs.file(constructorDefaultsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.constructorDefaultsArtifact", constructorDefaultsConformanceArtifact.get().asFile.absolutePath)
}

val functionDefaultsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-function-defaults.cpkt")
val generateFunctionDefaultsConformanceArtifact = tasks.register<Test>("generateFunctionDefaultsConformanceArtifact") {
    description = "Compiles Guest function default expressions for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*function defaults preserve expression evaluation bindings and dispatch*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/function-defaults/main.kt")
    outputs.file(functionDefaultsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.functionDefaultsArtifact", functionDefaultsConformanceArtifact.get().asFile.absolutePath)
}

val functionFieldsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-function-fields.cpkt")
val generateFunctionFieldsConformanceArtifact = tasks.register<Test>("generateFunctionFieldsConformanceArtifact") {
    description = "Compiles function-valued Guest class fields for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*function fields preserve callback ownership replacement accessors and specialization*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/function-fields/main.kt")
    outputs.file(functionFieldsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.functionFieldsArtifact", functionFieldsConformanceArtifact.get().asFile.absolutePath)
}

val nullableCallbacksConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-nullable-callbacks.cpkt")
val generateNullableCallbacksConformanceArtifact = tasks.register<Test>("generateNullableCallbacksConformanceArtifact") {
    description = "Compiles nullable Guest callbacks for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*nullable callbacks preserve safe invocation storage captures and specialization*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/nullable-callbacks/main.kt")
    outputs.file(nullableCallbacksConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.nullableCallbacksArtifact", nullableCallbacksConformanceArtifact.get().asFile.absolutePath)
}

val genericClassCapturesConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-generic-class-captures.cpkt")
val generateGenericClassCapturesConformanceArtifact = tasks.register<Test>("generateGenericClassCapturesConformanceArtifact") {
    description = "Compiles Guest generic class captures for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*generic class captures preserve concrete owners and escaping callbacks*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/generic-class-captures/main.kt")
    outputs.file(genericClassCapturesConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.genericClassCapturesArtifact", genericClassCapturesConformanceArtifact.get().asFile.absolutePath)
}

val genericInitializerCapturesConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-generic-initializer-captures.cpkt")
val generateGenericInitializerCapturesConformanceArtifact = tasks.register<Test>("generateGenericInitializerCapturesConformanceArtifact") {
    description = "Compiles Guest generic initialization captures for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*generic initialization captures preserve concrete symbols order and ownership*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/generic-initializer-captures/main.kt")
    outputs.file(genericInitializerCapturesConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.genericInitializerCapturesArtifact", genericInitializerCapturesConformanceArtifact.get().asFile.absolutePath)
}

val genericMethodsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-generic-methods.cpkt")
val generateGenericMethodsConformanceArtifact = tasks.register<Test>("generateGenericMethodsConformanceArtifact") {
    description = "Compiles Guest generic methods for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*generic methods preserve concrete owner and method captures*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/generic-methods/main.kt")
    outputs.file(genericMethodsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.genericMethodsArtifact", genericMethodsConformanceArtifact.get().asFile.absolutePath)
}

val genericLocalFunctionsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-generic-local-functions.cpkt")
val generateGenericLocalFunctionsConformanceArtifact = tasks.register<Test>("generateGenericLocalFunctionsConformanceArtifact") {
    description = "Compiles generic Guest local functions for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*generic local functions preserve concrete lexical captures and escaping references*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/generic-local-functions/main.kt")
    outputs.file(genericLocalFunctionsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.genericLocalFunctionsArtifact", genericLocalFunctionsConformanceArtifact.get().asFile.absolutePath)
}

val localFunctionsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-local-functions.cpkt")
val generateLocalFunctionsConformanceArtifact = tasks.register<Test>("generateLocalFunctionsConformanceArtifact") {
    description = "Compiles captured Guest local functions for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*local functions preserve recursive captures escaping references and defaults*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/local-functions/main.kt")
    outputs.file(localFunctionsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.localFunctionsArtifact", localFunctionsConformanceArtifact.get().asFile.absolutePath)
}

val defaultFunctionReferencesConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-default-function-references.cpkt")
val generateDefaultFunctionReferencesConformanceArtifact = tasks.register<Test>("generateDefaultFunctionReferencesConformanceArtifact") {
    description = "Compiles default-adapted Guest function references for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*default adapted function references preserve invocation defaults and receivers*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/default-function-references/main.kt")
    outputs.file(defaultFunctionReferencesConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.defaultFunctionReferencesArtifact", defaultFunctionReferencesConformanceArtifact.get().asFile.absolutePath)
}

val generateAdaptedConstructorsConformanceArtifact = tasks.register<Test>("generateAdaptedConstructorsConformanceArtifact") {
    description = "Compiles adapted Guest constructor references for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*default adapted constructor references lower to managed function values*")
    inputs.file(workerJar)
    outputs.file(adaptedConstructorsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.adaptedConstructorsArtifact", adaptedConstructorsConformanceArtifact.get().asFile.absolutePath)
}

val generateMutableFieldsConformanceArtifact = tasks.register<Test>("generateMutableFieldsConformanceArtifact") {
    description = "Compiles mutable Guest class fields for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*mutable constructor properties lower to instance field writes*")
    inputs.file(workerJar)
    outputs.file(mutableFieldsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.mutableFieldsArtifact", mutableFieldsConformanceArtifact.get().asFile.absolutePath)
}

val generateFunctionValuesConformanceArtifact = tasks.register<Test>("generateFunctionValuesConformanceArtifact") {
    description = "Compiles Guest zero-argument function values for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*supported function values lower to managed closures and shared capture cells*")
    inputs.file(workerJar)
    outputs.file(functionValuesConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.functionValuesArtifact", functionValuesConformanceArtifact.get().asFile.absolutePath)
}

val generateTransparentCallConformanceArtifact = tasks.register<Test>("generateTransparentCallConformanceArtifact") {
    description = "Compiles an ordinary project call across VM-task blocking for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*ordinary project call resumes transparently across host blocking*")
    inputs.file(workerJar)
    outputs.file(transparentCallConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.transparentCallArtifact", transparentCallConformanceArtifact.get().asFile.absolutePath)
}

val generateTasksConformanceArtifact = tasks.register<Test>("generateTasksConformanceArtifact") {
    description = "Compiles cooperative Guest tasks for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*direct top level ordinary task lowers to spawn and join*")
    inputs.file(workerJar)
    outputs.file(tasksConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.tasksArtifact", tasksConformanceArtifact.get().asFile.absolutePath)
}

tasks.register<Test>("generateGenericDataClassesConformanceArtifact") {
    description = "Compiles generic data classes for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*generic data classes preserve generated methods across specializations*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/generic-data-classes/main.kt")
    val output = layout.buildDirectory.file("generated/conformance/generic-data-classes.cpkt")
    outputs.file(output)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.genericDataClassesArtifact", output.get().asFile.absolutePath)
}

tasks.register<Test>("generateVarargSpreadConformanceArtifact") {
    description = "Compiles Guest vararg spreads for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*spread arguments preserve order copies and typed elements*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/vararg-spread/main.kt")
    val output = layout.buildDirectory.file("generated/conformance/vararg-spread.cpkt")
    outputs.file(output)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.varargSpreadArtifact", output.get().asFile.absolutePath)
}

val generateAsyncConformanceArtifact = tasks.register<Test>("generateAsyncConformanceArtifact") {
    description = "Compiles typed cooperative async results for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*async results preserve typed values captures and repeated task failures*")
    inputs.file(workerJar)
    val output = layout.buildDirectory.file("generated/conformance/async.cpkt")
    outputs.file(output)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.asyncArtifact", output.get().asFile.absolutePath)
}

tasks.register<Test>("generatePrimitiveSupertypesConformanceArtifact") {
    description = "Compiles primitive Number and Comparable views for native execution."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*primitive Number and Comparable views preserve conversions dispatch and covariance*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/primitive-supertypes.kt")
    val output = layout.buildDirectory.file("generated/conformance/primitive-supertypes.cpkt")
    outputs.file(output)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.primitiveSupertypesArtifact", output.get().asFile.absolutePath)
}

val generateCommandsConformanceArtifact = tasks.register<Test>("generateCommandsConformanceArtifact") {
    description = "Compiles immutable command descriptions and positional batch results."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*command descriptions capture values and batch results remain positional*")
    inputs.file(workerJar)
    val output = layout.buildDirectory.file("generated/conformance/commands.cpkt")
    outputs.file(output)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.commandsArtifact", output.get().asFile.absolutePath)
}

val generateTimerConformanceArtifact = tasks.register<Test>("generateTimerConformanceArtifact") {
    description = "Compiles a server-tick Guest task delay for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*task tick sleep lowers to one asynchronous timer request*")
    inputs.file(workerJar)
    outputs.file(timerConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.timerArtifact", timerConformanceArtifact.get().asFile.absolutePath)
}

val generateBlockingCallConformanceArtifact = tasks.register<Test>("generateBlockingCallConformanceArtifact") {
    description = "Compiles an ordinary Kotlin main with a VM-blocking call for native runtime conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*ordinary main lowers trusted terminal wait as vm blocking*")
    inputs.file(workerJar)
    outputs.file(blockingCallConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.blockingCallArtifact", blockingCallConformanceArtifact.get().asFile.absolutePath)
}

val generateExceptionsConformanceArtifact = tasks.register<Test>("generateExceptionsConformanceArtifact") {
    description = "Compiles a managed exception program for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*explicit exception preserves class and message for vm execution*")
    filter.includeTestsMatching("*require exception diagnostic preserves messages through catch and finally for vm execution*")
    filter.includeTestsMatching("*rocket landing require diagnostic survives asynchronous finally cleanup for vm execution*")
    filter.includeTestsMatching("*caught exception preserves identity hierarchy cause and expression result for vm execution*")
    filter.includeTestsMatching("*finally preserves normal exceptional and nonlocal exits for vm execution*")
    filter.includeTestsMatching("*assertions and exhaustive reference when share exceptions for vm execution*")
    filter.includeTestsMatching("*exceptions preserve failed task joins and cleanup across suspension for vm execution*")
    filter.includeTestsMatching("*integer arithmetic errors are catchable across calls and preserve finally for vm execution*")
    filter.includeTestsMatching("*array string null and cast errors are catchable with cleanup for vm execution*")
    filter.includeTestsMatching("*host failures preserve task identity call sites and cleanup for vm execution*")
    inputs.dir(rootProject.file("examples/rocket-landing/src/control"))
    inputs.file(workerJar)
    outputs.file(exceptionsConformanceArtifact)
    for (name in listOf("plain", "rethrow", "finally", "cause", "cleanup-caught", "gc-rethrow", "host-cleanup", "rocket")) {
        outputs.file(exceptionsConformanceArtifact.map { file -> File(file.asFile.absolutePath + ".require-$name.cpkt") })
    }
    outputs.file(exceptionsConformanceArtifact.map { file -> File(file.asFile.absolutePath + ".caught.cpkt") })
    outputs.file(exceptionsConformanceArtifact.map { file -> File(file.asFile.absolutePath + ".finally.cpkt") })
    outputs.file(exceptionsConformanceArtifact.map { file -> File(file.asFile.absolutePath + ".stdlib.cpkt") })
    outputs.file(exceptionsConformanceArtifact.map { file -> File(file.asFile.absolutePath + ".tasks.cpkt") })
    outputs.file(exceptionsConformanceArtifact.map { file -> File(file.asFile.absolutePath + ".suspend.cpkt") })
    outputs.file(exceptionsConformanceArtifact.map { file -> File(file.asFile.absolutePath + ".arithmetic.cpkt") })
    outputs.file(exceptionsConformanceArtifact.map { file -> File(file.asFile.absolutePath + ".operations.cpkt") })
    for (name in listOf("host-tasks", "host-state", "host-filesystem")) {
        outputs.file(exceptionsConformanceArtifact.map { file -> File(file.asFile.absolutePath + ".$name.cpkt") })
    }
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.exceptionsArtifact", exceptionsConformanceArtifact.get().asFile.absolutePath)
}

val generateWhenConformanceArtifact = tasks.register<Test>("generateWhenConformanceArtifact") {
    description = "Compiles a bounded Kotlin when program for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*bounded when lowers deterministically for vm execution*")
    inputs.file(workerJar)
    outputs.file(whenConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.whenArtifact", whenConformanceArtifact.get().asFile.absolutePath)
}

val generateArgvConformanceArtifact = tasks.register<Test>("generateArgvConformanceArtifact") {
    description = "Compiles a Kotlin Array<String> entry program for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*string array entry lowers deterministically for vm argv conformance*")
    inputs.file(workerJar)
    outputs.file(argvConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.argvArtifact", argvConformanceArtifact.get().asFile.absolutePath)
}

val generatePlatformScalarConformanceArtifact = tasks.register<Test>("generatePlatformScalarConformanceArtifact") {
    description = "Compiles a bounded native platform-scalar program for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*redstone side set preserves its bounded Int precondition*")
    inputs.file(workerJar)
    outputs.file(platformScalarConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.platformScalarArtifact", platformScalarConformanceArtifact.get().asFile.absolutePath)
}

val generateRedstoneConformanceArtifact = tasks.register<Test>("generateRedstoneConformanceArtifact") {
    description = "Compiles the deterministic redstone GPIO program for GameTest conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*redstone program lowers deterministically for vm conformance*")
    inputs.file(workerJar)
    outputs.file(redstoneConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.redstoneArtifact", redstoneConformanceArtifact.get().asFile.absolutePath)
}

val droneDockArtifact = layout.buildDirectory.file("generated/conformance/drone-dock.cpkt")
val generateDroneDockConformanceArtifact = tasks.register<Test>("generateDroneDockConformanceArtifact") {
    description = "Compiles the deterministic drone dock program for GameTest conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*drone dock program lowers deterministically for GameTest*")
    inputs.file(workerJar)
    outputs.file(droneDockArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.droneDockArtifact", droneDockArtifact.get().asFile.absolutePath)
}

val redstonePortArtifact = layout.buildDirectory.file("generated/conformance/redstone-port.cpkt")
val generateRedstonePortConformanceArtifact = tasks.register<Test>("generateRedstonePortConformanceArtifact") {
    description = "Compiles the deterministic remote redstone program for GameTest conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*redstone port program lowers deterministically for GameTest*")
    inputs.file(workerJar)
    outputs.file(redstonePortArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.redstonePortArtifact", redstonePortArtifact.get().asFile.absolutePath)
}

val generateKeyboardConformanceArtifact = tasks.register<Test>("generateKeyboardConformanceArtifact") {
    description = "Compiles the keyboard capture program for native GameTest verification."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*keyboard capture lowers selected keys and snapshot readers for GameTest*")
    inputs.file(workerJar)
    val artifact = layout.buildDirectory.file("generated/conformance/keyboard.cpkt")
    outputs.file(artifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.keyboardArtifact", artifact.get().asFile.absolutePath)
}

val generateSoundConformanceArtifact = tasks.register<Test>("generateSoundConformanceArtifact") {
    description = "Compiles the deterministic sound program for GameTest conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*sound beep lowers deterministically to a blocking Boolean capability operation*")
    inputs.file(workerJar)
    outputs.file(soundConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.soundArtifact", soundConformanceArtifact.get().asFile.absolutePath)
}

val generateDisplayConformanceArtifact = tasks.register<Test>("generateDisplayConformanceArtifact") {
    description = "Compiles the deterministic text display program for GameTest conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*text display program lowers deterministically for GameTest*")
    inputs.file(workerJar)
    outputs.file(displayConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.displayArtifact", displayConformanceArtifact.get().asFile.absolutePath)
}

val graphicalDisplayHibernationArtifact = layout.buildDirectory.file("generated/conformance/graphical-display-hibernation.cpkt")
val graphicalDisplayArtifact = layout.buildDirectory.file("generated/conformance/graphical-display.cpkt")
val generateGraphicalDisplayConformanceArtifact = tasks.register<Test>("generateGraphicalDisplayConformanceArtifact") {
    description = "Compiles RGB drawing, mode selection and frame publication for real display GameTests."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*graphical display API lowers modes RGB images and exception safe frames*")
    filter.includeTestsMatching("*graphical display open frame survives hibernation for GameTest*")
    inputs.file(workerJar)
    outputs.file(graphicalDisplayArtifact)
    outputs.file(graphicalDisplayHibernationArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.graphicalDisplayArtifact", graphicalDisplayArtifact.get().asFile.absolutePath)
    systemProperty("compukter.vm.graphicalDisplayHibernationArtifact", graphicalDisplayHibernationArtifact.get().asFile.absolutePath)
}

val generateIntLoopsConformanceArtifact = tasks.register<Test>("generateIntLoopsConformanceArtifact") {
    description = "Compiles allocation-free Kotlin Int loops for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*allocation free Int loops lower deterministically for vm execution*")
    filter.includeTestsMatching("*primitive ranges preserve bounds steps termination and floating membership*")
    filter.includeTestsMatching("*do while loops preserve post test order jumps cleanup and exceptions for vm execution*")
    filter.includeTestsMatching("*labeled loop jumps preserve target advancement and cleanup for vm execution*")
    inputs.file(workerJar)
    outputs.file(intLoopsConformanceArtifact)
    outputs.file(intLoopsConformanceArtifact.map { it.asFile.resolveSibling("${it.asFile.name}.ranges.cpkt") })
    outputs.file(intLoopsConformanceArtifact.map { it.asFile.resolveSibling("${it.asFile.name}.do-while.cpkt") })
    outputs.file(intLoopsConformanceArtifact.map { it.asFile.resolveSibling("${it.asFile.name}.labeled-loops.cpkt") })
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.intLoopsArtifact", intLoopsConformanceArtifact.get().asFile.absolutePath)
}

val generateIntArrayConformanceArtifact = tasks.register<Test>("generateIntArrayConformanceArtifact") {
    description = "Compiles specialized Kotlin IntArray operations for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*specialized IntArray lowers deterministically for vm conformance*")
    inputs.file(workerJar)
    outputs.file(intArrayConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.intArrayArtifact", intArrayConformanceArtifact.get().asFile.absolutePath)
}

val generateReferenceArrayConformanceArtifact = tasks.register<Test>("generateReferenceArrayConformanceArtifact") {
    description = "Compiles specialized primitive and typed reference Guest arrays for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*primitive generic arrays specialize dense storage and reference boundary copies for vm execution*")
    filter.includeTestsMatching("*reference arrays preserve Guest class elements and aliases*")
    filter.includeTestsMatching("*reference array loops preserve specialized elements source identity and cleanup for vm execution*")
    inputs.file(workerJar)
    outputs.file(referenceArrayConformanceArtifact.map { it.asFile.resolveSibling("${it.asFile.name}.packed.cpkt") })
    outputs.file(referenceArrayConformanceArtifact)
    outputs.file(referenceArrayConformanceArtifact.map { it.asFile.resolveSibling("${it.asFile.name}.loops.cpkt") })
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.referenceArrayArtifact", referenceArrayConformanceArtifact.get().asFile.absolutePath)
}

val generateNullableReferencesConformanceArtifact = tasks.register<Test>("generateNullableReferencesConformanceArtifact") {
    description = "Compiles nullable Guest Kotlin references for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*nullable references lower null comparisons Elvis and reference safe calls*")
    inputs.file(workerJar)
    outputs.file(nullableReferencesConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.nullableReferenceArtifact", nullableReferencesConformanceArtifact.get().asFile.absolutePath)
}

val generateLongConformanceArtifact = tasks.register<Test>("generateLongConformanceArtifact") {
    description = "Compiles Guest Kotlin Long operations and text output for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*Long arithmetic conversions comparisons and text lower for vm conformance*")
    inputs.file(workerJar)
    outputs.file(longConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.longArtifact", longConformanceArtifact.get().asFile.absolutePath)
}

val generateGenericFunctionsConformanceArtifact = tasks.register<Test>("generateGenericFunctionsConformanceArtifact") {
    description = "Compiles specialized Guest generic functions for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*generic identity specializes primitive and reference calls*")
    inputs.file(workerJar)
    outputs.file(genericFunctionsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.genericFunctionsArtifact", genericFunctionsConformanceArtifact.get().asFile.absolutePath)
}

val generateGenericCellConformanceArtifact = tasks.register<Test>("generateGenericCellConformanceArtifact") {
    description = "Compiles a specialized Guest generic class for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*generic cell specializes field layout and preserves aliases*")
    inputs.file(workerJar)
    outputs.file(genericCellConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.genericCellArtifact", genericCellConformanceArtifact.get().asFile.absolutePath)
}

val generateGenericInterfaceConformanceArtifact = tasks.register<Test>("generateGenericInterfaceConformanceArtifact") {
    description = "Compiles concrete Guest generic interface dispatch for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*generic interface dispatch retains concrete Int and reference types*")
    inputs.file(workerJar)
    outputs.file(genericInterfaceConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.genericInterfaceArtifact", genericInterfaceConformanceArtifact.get().asFile.absolutePath)
}

tasks.register<Test>("generateProviderDefaultsConformanceArtifact") {
    description = "Compiles inherited generic provider selection methods for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*generic interface selection defaults preserve inherited typed callbacks*")
    filter.includeTestsMatching("*collection first preserves nullable values and throws only on absence*")
    inputs.file(workerJar)
    outputs.file(providerDefaultsConformanceArtifact)
    outputs.file(strictFirstConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.providerDefaultsArtifact", providerDefaultsConformanceArtifact.get().asFile.absolutePath)
    systemProperty("compukter.vm.strictFirstArtifact", strictFirstConformanceArtifact.get().asFile.absolutePath)
}

val peripheralQueriesConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-peripheral-queries.cpkt")
tasks.register<Test>("generatePeripheralQueriesConformanceArtifact") {
    description = "Compiles canonical peripheral companion queries for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*canonical peripheral companion specializes shared typed queries*")
    inputs.file(workerJar)
    outputs.file(peripheralQueriesConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.peripheralQueriesArtifact", peripheralQueriesConformanceArtifact.get().asFile.absolutePath)
}

tasks.register<Test>("generateSingletonProvidersConformanceArtifact") {
    description = "Compiles managed singleton companion providers for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*singleton companions retain identity state and generic provider dispatch*")
    filter.includeTestsMatching("*addon companion provider imports one singleton and inherited generic methods*")
    inputs.files(addonGuestApiFixtureBundle)
    inputs.file(workerJar)
    outputs.file(singletonProvidersConformanceArtifact)
    outputs.file(addonProvidersConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.addonGuestApiFixture", addonGuestApiFixtureBundle.singleFile.absolutePath)
    systemProperty("compukter.vm.singletonProvidersArtifact", singletonProvidersConformanceArtifact.get().asFile.absolutePath)
    systemProperty("compukter.vm.addonProvidersArtifact", addonProvidersConformanceArtifact.get().asFile.absolutePath)
}

val generateListConformanceArtifact = tasks.register<Test>("generateListConformanceArtifact") {
    description = "Compiles typed read-only Guest lists for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*read only lists retain typed Int String and guest references*")
    inputs.file(workerJar)
    outputs.file(listConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.listArtifact", listConformanceArtifact.get().asFile.absolutePath)
}

val generateListAnyConformanceArtifact = tasks.register<Test>("generateListAnyConformanceArtifact") {
    description = "Compiles covariant Int list reads through Any for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*list Int covariance to Any preserves the list and boxes reads*")
    inputs.file(workerJar)
    outputs.file(listAnyConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.listAnyArtifact", listAnyConformanceArtifact.get().asFile.absolutePath)
}

val generateValueClassBoxesConformanceArtifact = tasks.register<Test>("generateValueClassBoxesConformanceArtifact") {
    description = "Compiles nominal value-class boxes and collections for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*value class boxes preserve nominal types nullable collections and iteration*")
    filter.includeTestsMatching("*value class boxes share canonical identity across precompiled addon functions*")
    inputs.files(addonGuestApiFixtureBundle)
    inputs.file(workerJar)
    val artifact = layout.buildDirectory.file("generated/conformance/kotlin-value-class-boxes.cpkt")
    outputs.file(artifact)
    outputs.file(artifact.map { File(it.asFile.absolutePath + ".addon.cpkt") })
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.addonGuestApiFixture", addonGuestApiFixtureBundle.singleFile.absolutePath)
    systemProperty("compukter.vm.valueClassBoxesArtifact", artifact.get().asFile.absolutePath)
}

val generateMfvcConformanceArtifact = tasks.register<Test>("generateMfvcConformanceArtifact") {
    description = "Compiles nominal value-class boxes and collections for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*multi field value classes preserve direct layouts nested calls and managed boundaries*")
    filter.includeTestsMatching("*multi field value classes share canonical layouts across precompiled addon boundaries*")
    inputs.files(addonGuestApiFixtureBundle)
    inputs.file(workerJar)
    val artifact = layout.buildDirectory.file("generated/conformance/kotlin-mfvc.cpkt")
    outputs.file(artifact)
    outputs.file(artifact.map { File(it.asFile.absolutePath + ".addon.cpkt") })
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.addonGuestApiFixture", addonGuestApiFixtureBundle.singleFile.absolutePath)
    systemProperty("compukter.vm.mfvcArtifact", artifact.get().asFile.absolutePath)
}

val generateNullableCollectionsConformanceArtifact = tasks.register<Test>("generateNullableCollectionsConformanceArtifact") {
    description = "Compiles nullable Int and collection elements for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*nullable Int and collection elements preserve values and nulls*")
    inputs.file(workerJar)
    outputs.file(nullableCollectionsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.nullableCollectionsArtifact", nullableCollectionsConformanceArtifact.get().asFile.absolutePath)
}

val generateCollectionSelectionConformanceArtifact = tasks.register<Test>("generateCollectionSelectionConformanceArtifact") {
    description = "Compiles nullable collection selection for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*collection nullable selection preserves traversal values and identity*")
    inputs.file(workerJar)
    outputs.file(collectionSelectionConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.collectionSelectionArtifact", collectionSelectionConformanceArtifact.get().asFile.absolutePath)
}

val generateFoldConformanceArtifact = tasks.register<Test>("generateFoldConformanceArtifact") {
    description = "Compiles Iterable fold for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*Iterable fold specializes independent element and accumulator types*")
    inputs.file(workerJar)
    outputs.file(foldConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.foldArtifact", foldConformanceArtifact.get().asFile.absolutePath)
}

val generateMapConformanceArtifact = tasks.register<Test>("generateMapConformanceArtifact") {
    description = "Compiles Iterable map for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*Iterable map preserves order independent types and nullable identity*")
    inputs.file(workerJar)
    outputs.file(mapConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.mapArtifact", mapConformanceArtifact.get().asFile.absolutePath)
}

val generateScopeConformanceArtifact = tasks.register<Test>("generateScopeConformanceArtifact") {
    description = "Compiles Guest scope functions for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*stdlib scope functions execute with inline receiver and nullable semantics*")
    inputs.file(workerJar)
    outputs.file(scopeConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.scopeArtifact", scopeConformanceArtifact.get().asFile.absolutePath)
}

val generateMapNotNullConformanceArtifact = tasks.register<Test>("generateMapNotNullConformanceArtifact") {
    description = "Compiles Iterable mapNotNull for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*Iterable mapNotNull preserves traversal narrowing and identity*")
    inputs.file(workerJar)
    outputs.file(mapNotNullConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.mapNotNullArtifact", mapNotNullConformanceArtifact.get().asFile.absolutePath)
}

val generateDestinationConformanceArtifact = tasks.register<Test>("generateDestinationConformanceArtifact") {
    description = "Compiles Iterable destination operations for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*Iterable destination operations append preserve types and return identity*")
    inputs.file(workerJar)
    outputs.file(destinationConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.destinationArtifact", destinationConformanceArtifact.get().asFile.absolutePath)
}

val generateFilterConformanceArtifact = tasks.register<Test>("generateFilterConformanceArtifact") {
    description = "Compiles Iterable filter for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*Iterable filter preserves traversal nullable elements and identity*")
    inputs.file(workerJar)
    outputs.file(filterConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.filterArtifact", filterConformanceArtifact.get().asFile.absolutePath)
}

val generateFilterNotNullConformanceArtifact = tasks.register<Test>("generateFilterNotNullConformanceArtifact") {
    description = "Compiles Iterable filterNotNull for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*Iterable filterNotNull narrows boxed Int and reference elements*")
    inputs.file(workerJar)
    outputs.file(filterNotNullConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.filterNotNullArtifact", filterNotNullConformanceArtifact.get().asFile.absolutePath)
}

val generateTextStdlibConformanceArtifact = tasks.register<Test>("generateTextStdlibConformanceArtifact") {
    description = "Compiles guest text helpers for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*text stdlib preserves UTF16 cleanup search extraction and transformations*")
    inputs.file(workerJar)
    outputs.file(textStdlibConformanceArtifact)
    outputs.file(textStdlibConformanceArtifact.map { it.asFile.resolveSibling("${it.asFile.name}.failure.cpkt") })
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.textStdlibArtifact", textStdlibConformanceArtifact.get().asFile.absolutePath)
}

val generateCollectionSemanticsConformanceArtifact = tasks.register<Test>("generateCollectionSemanticsConformanceArtifact") {
    description = "Compiles Guest collection equality, hashing and text for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*collection value semantics compare specializations entries and live views*")
    filter.includeTestsMatching("*collection value semantics preserve all scalar families and floating boxes*")
    filter.includeTestsMatching("*collection read adapters are absent from source API*")
    inputs.file(workerJar)
    inputs.files(addonGuestApiFixtureBundle)
    systemProperty("compukters.addonGuestApiFixture", addonGuestApiFixtureBundle.singleFile.absolutePath)
    val artifact = layout.buildDirectory.file("generated/conformance/kotlin-collection-semantics.cpkt")
    outputs.file(artifact)
    listOf("maps", "nested", "map-values", "set-nested", "keys", "custom", "value-types", "self", "callbacks", "library").forEach { fixture -> outputs.file(artifact.map { it.asFile.resolveSibling("collection-$fixture.cpkt") }) }
    (0..5).forEach { batch -> outputs.file(artifact.map { it.asFile.resolveSibling("collection-scalars-$batch.cpkt") }) }
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.collectionSemanticsArtifact", artifact.get().asFile.absolutePath)
}

val generateHashCollectionsConformanceArtifact = tasks.register<Test>("generateHashCollectionsConformanceArtifact") {
    description = "Compiles Guest hash maps and sets for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*hash maps and sets preserve collisions nulls mutation and live views*")
    filter.includeTestsMatching("*hash collections preserve nominal value class keys*")
    filter.includeTestsMatching("*hash collections preserve primitive and nullable storage*")
    filter.includeTestsMatching("*hash collections support all twelve primitive families*")
    filter.includeTestsMatching("*hash collection inventory example compiles and executes*")
    inputs.dir(rootProject.layout.projectDirectory.dir("examples/inventory-report/src"))
    filter.includeTestsMatching("*hash collection Pair API executes without collection construction*")
    filter.includeTestsMatching("*hash collection spread factories report a target diagnostic*")
    filter.includeTestsMatching("*hash collection factories preserve arguments pairs and defaults*")
    filter.includeTestsMatching("*hash collection factories preserve value classes and generic forwarding*")
    filter.includeTestsMatching("*mutable hash collections remain invariant*")
    filter.includeTestsMatching("*hash collections retain ordinary heap quota failures*")
    filter.includeTestsMatching("*hash collection unsupported widening reports a target diagnostic*")
    inputs.file(workerJar)
    val artifact = layout.buildDirectory.file("generated/conformance/kotlin-hash-collections.cpkt")
    outputs.file(artifact)
    outputs.file(artifact.map { it.asFile.resolveSibling("${it.asFile.name}.values.cpkt") })
    outputs.file(artifact.map { it.asFile.resolveSibling("${it.asFile.name}.primitives.cpkt") })
    outputs.file(artifact.map { it.asFile.resolveSibling("${it.asFile.name}.failure.cpkt") })
    outputs.file(artifact.map { it.asFile.resolveSibling("${it.asFile.name}.factories.cpkt") })
    outputs.file(artifact.map { it.asFile.resolveSibling("${it.asFile.name}.factory-values.cpkt") })
    outputs.file(artifact.map { it.asFile.resolveSibling("${it.asFile.name}.pair.cpkt") })
    outputs.file(artifact.map { it.asFile.resolveSibling("${it.asFile.name}.inventory.cpkt") })
    (0..5).forEach { batch -> outputs.file(artifact.map { it.asFile.resolveSibling("hash-scalars-$batch.cpkt") }) }
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.hashCollectionsArtifact", artifact.get().asFile.absolutePath)
}

val generateMutableListConformanceArtifact = tasks.register<Test>("generateMutableListConformanceArtifact") {
    description = "Compiles mutable ArrayList for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*mutable ArrayList preserves growth mutation and read only views*")
    filter.includeTestsMatching("*primitive lists preserve storage mutation nullable and Any views*")
    inputs.file(workerJar)
    outputs.file(mutableListConformanceArtifact)
    (0..3).forEach { batch ->
        outputs.file(mutableListConformanceArtifact.map { it.asFile.resolveSibling("primitive-lists-$batch.cpkt") })
    }
    outputs.file(mutableListConformanceArtifact.map { it.asFile.resolveSibling("${it.asFile.name}.failure.cpkt") })
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.mutableListArtifact", mutableListConformanceArtifact.get().asFile.absolutePath)
}

val generateListAnyQuotaConformanceArtifact = tasks.register<Test>("generateListAnyQuotaConformanceArtifact") {
    description = "Compiles covariant Int list reads under quota and GC pressure."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*list Any boxes survive quota slices and garbage collection*")
    inputs.file(workerJar)
    outputs.file(listAnyQuotaConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.listAnyQuotaArtifact", listAnyQuotaConformanceArtifact.get().asFile.absolutePath)
}

val generateListBoundsConformanceArtifact = tasks.register<Test>("generateListBoundsConformanceArtifact") {
    description = "Compiles out-of-range Guest list indexing for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*list index outside bounds compiles to trapped array access*")
    inputs.file(workerJar)
    outputs.file(listBoundsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.listBoundsArtifact", listBoundsConformanceArtifact.get().asFile.absolutePath)
}

val generateListQuotaConformanceArtifact = tasks.register<Test>("generateListQuotaConformanceArtifact") {
    description = "Compiles repeated Guest list iteration for pinned VM quota conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*list iterator resumes across quota slices*")
    inputs.file(workerJar)
    outputs.file(listQuotaConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.listQuotaArtifact", listQuotaConformanceArtifact.get().asFile.absolutePath)
}

val generateGenericLibraryConformanceArtifact = tasks.register<Test>("generateGenericLibraryConformanceArtifact") {
    description = "Compiles a source-distributed generic library consumer for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*source library generic functions and classes specialize in consumer*")
    inputs.file(workerJar)
    outputs.file(genericLibraryConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.genericLibraryArtifact", genericLibraryConformanceArtifact.get().asFile.absolutePath)
}

val generateFloatConformanceArtifact = tasks.register<Test>("generateFloatConformanceArtifact") {
    description = "Compiles Guest Kotlin Float operations and text output for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*Float arithmetic conversions comparisons and text lower for vm conformance*")
    inputs.file(workerJar)
    outputs.file(floatConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.floatArtifact", floatConformanceArtifact.get().asFile.absolutePath)
}

val generateDoubleConformanceArtifact = tasks.register<Test>("generateDoubleConformanceArtifact") {
    description = "Compiles Guest Kotlin Double operations and text output for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*Double arithmetic conversions comparisons boxing and text lower for vm conformance*")
    inputs.file(workerJar)
    outputs.file(doubleConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.doubleArtifact", doubleConformanceArtifact.get().asFile.absolutePath)
}

val generateDoubleArrayConformanceArtifact = tasks.register<Test>("generateDoubleArrayConformanceArtifact") {
    description = "Compiles Guest Kotlin DoubleArray storage, copying, iteration, and failures for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*DoubleArray storage copying iteration and failures lower for vm conformance*")
    inputs.file(workerJar)
    outputs.file(doubleArrayConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.doubleArrayArtifact", doubleArrayConformanceArtifact.get().asFile.absolutePath)
}

val generateStringCompareConformanceArtifact = tasks.register<Test>("generateStringCompareConformanceArtifact") {
    description = "Compiles Guest Kotlin string ordering for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*String compareTo and ordering operators lower UTF-16 order for vm conformance*")
    inputs.file(workerJar)
    outputs.file(stringCompareConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.stringCompareArtifact", stringCompareConformanceArtifact.get().asFile.absolutePath)
}

val generateScalarCompareConformanceArtifact = tasks.register<Test>("generateScalarCompareConformanceArtifact") {
    description = "Compiles Guest Kotlin Char and Boolean ordering for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*Char and Boolean compareTo preserve scalar ordering for vm conformance*")
    inputs.file(workerJar)
    outputs.file(scalarCompareConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.scalarCompareArtifact", scalarCompareConformanceArtifact.get().asFile.absolutePath)
}

val generateShellArtifact = tasks.register<Test>("generateShellArtifact") {
    description = "Compiles the checked-in no-std Kotlin shell into a deterministic Compukter Artifact."
    group = "build"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*checked in shell compiles deterministically*")
    inputs.file(rootProject.file("system/programs/shell.kt"))
    inputs.file(rootProject.file("system/programs/shell/Lexer.kt"))
    inputs.file(rootProject.file("system/programs/shell/ShellEditor.kt"))
    inputs.file(rootProject.file("system/programs/shell/Completion.kt"))
    inputs.file(workerJar)
    val standaloneShell = layout.buildDirectory.file("generated/conformance/standalone-shell.cpkt")
    outputs.file(standaloneShell)
    systemProperty("compukters.shell.standalone", standaloneShell.get().asFile.absolutePath)
    outputs.file(shellArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.shell.artifact", shellArtifact.get().asFile.absolutePath)
}

val generateNetdArtifact = tasks.register<Test>("generateNetdArtifact") {
    description = "Compiles the checked-in Guest Kotlin network daemon, CLI and remote console into separate artifacts."
    group = "build"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*checked in network programs compile deterministically*")
    inputs.file(rootProject.file("system/programs/NetworkAddress.kt"))
    inputs.file(rootProject.file("system/programs/NetworkSettings.kt"))
    listOf("netd", "net", "remote").forEach { name ->
        inputs.file(rootProject.file("system/programs/$name.kt"))
        val artifact = layout.buildDirectory.file("generated/system/$name.cpkt")
        outputs.file(artifact)
        systemProperty("compukters.$name.artifact", artifact.get().asFile.absolutePath)
    }
    inputs.file(rootProject.file("system/programs/shell/Completion.kt"))
    inputs.file(rootProject.file("system/programs/shell/ShellEditor.kt"))
    inputs.file(rootProject.file("system/programs/shell/Lexer.kt"))
    inputs.file(workerJar)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
}

val generateBootArtifact = tasks.register<Test>("generateBootArtifact") {
    description = "Compiles the checked-in no-std Kotlin boot program into a deterministic Compukter Artifact."
    group = "build"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*checked in boot compiles deterministically with process intrinsic*")
    inputs.file(rootProject.file("system/programs/boot.kt"))
    inputs.file(workerJar)
    outputs.file(bootArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.boot.artifact", bootArtifact.get().asFile.absolutePath)
}

val generateServiceTestArtifacts = tasks.register<Test>("generateServiceTestArtifacts") {
    description = "Compiles the isolated IPC service fixtures."
    group = "build"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*service and virtual device client run as independent processes*")
    val services = layout.buildDirectory.dir("generated/conformance/services")
    inputs.file(workerJar)
    outputs.dir(services)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.services.directory", services.get().asFile.absolutePath)
}

val generateKotlincArtifact = tasks.register<Test>("generateKotlincArtifact") {
    description = "Compiles the checked-in no-std Kotlin compiler CLI into a deterministic Compukter Artifact."
    group = "build"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*checked in kotlinc compiles deterministically*")
    inputs.file(rootProject.file("system/programs/kotlinc.kt"))
    inputs.file(workerJar)
    outputs.file(kotlincArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.kotlinc.artifact", kotlincArtifact.get().asFile.absolutePath)
}

val generateCompilationArtifact = tasks.register<Test>("generateCompilationArtifact") {
    description = "Compiles typed Guest compiler and process Path APIs for native runtime integration."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*typed compiler facade lowers Path results and rejects removed APIs*")
    inputs.file(workerJar)
    val artifact = layout.buildDirectory.file("generated/conformance/compilation.cpkt")
    outputs.file(artifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.compilation.artifact", artifact.get().asFile.absolutePath)
}

val generateFilesystemArtifact = tasks.register<Test>("generateFilesystemArtifact") {
    description = "Compiles the portable filesystem Guest contract for native runtime integration."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*portable filesystem API executes binary text snapshots and atomic drafts*")
    filter.includeTestsMatching("*lexical Guest paths need no filesystem capability*")
    inputs.file(workerJar)
    val artifact = layout.buildDirectory.file("generated/conformance/filesystem.cpkt")
    val lexicalArtifact = layout.buildDirectory.file("generated/conformance/lexical-path.cpkt")
    outputs.files(artifact, lexicalArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.filesystem.artifact", artifact.get().asFile.absolutePath)
    systemProperty("compukters.lexicalPath.artifact", lexicalArtifact.get().asFile.absolutePath)
}

val generateEditArtifact = tasks.register<Test>("generateEditArtifact") {
    description = "Compiles the checked-in no-std Kotlin editor into a deterministic Compukter Artifact."
    group = "build"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*checked in editor compiles deterministically*")
    inputs.file(rootProject.file("system/programs/edit.kt"))
    inputs.file(workerJar)
    outputs.file(editArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.edit.artifact", editArtifact.get().asFile.absolutePath)
}

val generateCmatrixArtifact = tasks.register<Test>("generateCmatrixArtifact") {
    description = "Compiles the checked-in Guest Kotlin cmatrix program into a deterministic Compukter Artifact."
    group = "build"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*checked in cmatrix program compiles deterministically*")
    inputs.file(rootProject.file("system/programs/cmatrix.kt"))
    inputs.file(workerJar)
    outputs.file(cmatrixArtifact)
    outputs.file(cmatrixArtifact.map { it.asFile.resolveSibling("${it.asFile.name}.strings.cpkt") })
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.cmatrix.artifact", cmatrixArtifact.get().asFile.absolutePath)
}

val generateVmbenchArtifact = tasks.register<Test>("generateVmbenchArtifact") {
    description = "Compiles the checked-in deterministic VM benchmark into a Compukter Artifact."
    group = "build"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*checked in vm benchmark compiles deterministically*")
    inputs.file(rootProject.file("system/programs/vmbench.kt"))
    inputs.file(rootProject.file("system/programs/vmbench-workload.kt"))
    inputs.file(workerJar)
    outputs.file(vmbenchArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.vmbench.artifact", vmbenchArtifact.get().asFile.absolutePath)
}

val generateVmbenchAgentArtifact = tasks.register<Test>("generateVmbenchAgentArtifact") {
    description = "Compiles the checked-in headless VM benchmark agent into a Compukter Artifact."
    group = "build"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*checked in vm benchmark agent compiles deterministically*")
    inputs.file(rootProject.file("system/programs/vmbench-agent.kt"))
    inputs.file(rootProject.file("system/programs/vmbench-workload.kt"))
    inputs.file(workerJar)
    outputs.file(vmbenchAgentArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.vmbenchAgent.artifact", vmbenchAgentArtifact.get().asFile.absolutePath)
}

val workerMeasurementReport = layout.buildDirectory.file("reports/worker/measurements.json")
val sharedToolingPayloadDirectory = project(":tooling-runtime").layout.buildDirectory.dir("tooling-bundle/content")

val forkedWorkerTest = tasks.register<Test>("forkedWorkerTest") {
    dependsOn(":tooling-runtime:prepareToolingRuntimeBundle")
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("ru.lazyhat.compukters.compiler.worker.integration.*")
    shouldRunAfter(tasks.test)
    inputs.dir(sharedToolingPayloadDirectory)
    outputs.file(workerMeasurementReport)
    systemProperty("compukters.worker.payload", sharedToolingPayloadDirectory.get().asFile.absolutePath)
    systemProperty("compukters.worker.java", javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }.get().executablePath.asFile.absolutePath)
    systemProperty("compukters.worker.test-classpath", sourceSets.test.get().runtimeClasspath.asPath)
    systemProperty("compukters.worker.measurement-report", workerMeasurementReport.get().asFile.absolutePath)
}

tasks.check {
    dependsOn(forkedWorkerTest)
}

val compilerModuleNames =
    setOf(
        "kotlin-compiler",
        "kotlin-compiler-embeddable",
        "kotlin-scripting-compiler-embeddable",
        "kotlin-scripting-compiler-impl-embeddable",
    )
val nonWorkerIsolationChecks =
    rootProject.allprojects
        .filter {
            it != project &&
                it.path !in
                setOf(
                    ":compiler-client",
                    ":compiler-k2-engine",
                    ":ide-analysis-k2",
                    ":ide-kotlin-formatter",
                    ":platform-k2",
                )
        }
        .map { candidate ->
            val isolationCheck = candidate.tasks.register<AssertForbiddenRuntimeModules>("assertNoK2CompilerRuntime") {
                forbiddenNames.set(compilerModuleNames)
            }
            candidate.plugins.withId("java") {
                isolationCheck.configure {
                    moduleNames.set(candidate.configurations.getByName("runtimeClasspath").runtimeModuleNames())
                }
            }
            isolationCheck
        }

val assertCompilerWorkerIsolation = tasks.register("assertCompilerWorkerIsolation") {
    dependsOn(prepareCompilerWorkerPayload, nonWorkerIsolationChecks, ":compiler-client:assertNoK2CompilerRuntime")
    val actionGuestPlatformSources = objects.fileCollection().from(guestPlatformSources)
    val actionPinnedKotlinVersion = pinnedKotlinVersion
    val actionWorkerJar = workerJar
    val actionWorkerPayloadDirectory = workerPayloadDirectory
    val actionWorkerRuntimeClasspath = objects.fileCollection().from(workerRuntimeClasspath)
    val workerModules = workerRuntimeClasspath.runtimeModuleCoordinates()
    inputs.property("workerModules", workerModules)
    doLast {
        val workerArtifacts = workerModules.get()
        val compilerVersions =
            workerArtifacts
                .filter { it.name == "kotlin-compiler" }
                .map { it.version }
                .toSet()
        check(compilerVersions == setOf(actionPinnedKotlinVersion)) {
            "kotlin-compiler must resolve exactly to $actionPinnedKotlinVersion, got $compilerVersions"
        }
        val forbiddenCompilerModules =
            workerArtifacts.filter {
                it.name in
                    setOf(
                        "kotlin-compiler-embeddable",
                        "kotlin-scripting-compiler-embeddable",
                        "kotlin-scripting-compiler-impl-embeddable",
                    )
            }
        check(forbiddenCompilerModules.isEmpty()) {
            "compiler worker contains forbidden embeddable or scripting compiler artifacts: $forbiddenCompilerModules"
        }

        val registrarPath = "META-INF/services/org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar"
        val registrars = ZipFile(actionWorkerJar.get().asFile).use { archive ->
            archive.entries().asSequence().filter { it.name == registrarPath }.map { it.name }.toList()
        }
        check(registrars.isEmpty()) { "worker adapter jar must not duplicate the compiler engine registrar" }

        val payloadLibraries = actionWorkerPayloadDirectory.get().asFile.toPath().resolve("lib")
        val actualNames = Files.list(payloadLibraries).use { paths -> paths.map { it.fileName.toString() }.toList().toSet() }
        val expectedNames =
            (actionWorkerRuntimeClasspath.files + actionGuestPlatformSources.files + actionWorkerJar.get().asFile)
                .map { it.name }
                .toSet()
        check(actualNames == expectedNames) { "worker payload differs from its fixed resolved runtime classpath" }
        val forbiddenGroups = listOf("minecraft", "neoforge", "fabric", "architectury")
        val forbidden = workerArtifacts.filter { artifact -> forbiddenGroups.any { it in artifact.group.lowercase() } }
        check(forbidden.isEmpty()) { "worker payload contains game or mod-loader artifacts: $forbidden" }
    }
}

tasks.check {
    dependsOn(assertCompilerWorkerIsolation)
}

val collectionBenchmarkArtifacts = layout.buildDirectory.dir("generated/benchmarks/collections")

tasks.register<Test>("generateCollectionBenchmarkArtifacts") {
    description = "Compiles opt-in collection representation measurement workloads."
    group = "benchmark"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*collection representation benchmark artifacts compile*")
    inputs.file(workerJar)
    outputs.dir(collectionBenchmarkArtifacts)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.bench.collectionsOutput", collectionBenchmarkArtifacts.get().asFile.absolutePath)
}

val objectArrayBenchmarkArtifacts = layout.buildDirectory.dir("generated/benchmarks/object-arrays")

val transientBenchmarkArtifacts = layout.buildDirectory.dir("generated/benchmarks/transient-allocations")

tasks.register<Test>("generateTransientAllocationBenchmarkArtifacts") {
    description = "Compiles opt-in loop, fold, and closure allocation workloads."
    group = "benchmark"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*transient allocation benchmark artifacts compile*")
    inputs.file(workerJar)
    outputs.dir(transientBenchmarkArtifacts)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.bench.transientOutput", transientBenchmarkArtifacts.get().asFile.absolutePath)
}

tasks.register<Test>("generateObjectArrayBenchmarkArtifacts") {
    description = "Compiles opt-in object-array peak Guest heap workloads."
    group = "benchmark"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*object array heap benchmark artifacts compile*")
    inputs.file(workerJar)
    outputs.dir(objectArrayBenchmarkArtifacts)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.bench.objectArraysOutput", objectArrayBenchmarkArtifacts.get().asFile.absolutePath)
}

val objectCollectionBenchmarkArtifacts = layout.buildDirectory.dir("generated/benchmarks/object-collections")

tasks.register<Test>("generateObjectCollectionBenchmarkArtifacts") {
    description = "Compiles opt-in object-collection peak Guest heap workloads."
    group = "benchmark"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*object collection heap benchmark artifacts compile*")
    inputs.file(workerJar)
    outputs.dir(objectCollectionBenchmarkArtifacts)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.bench.objectCollectionsOutput", objectCollectionBenchmarkArtifacts.get().asFile.absolutePath)
}

val collectionReuseCount = providers.gradleProperty("compukterCollectionReuseCount").orElse("1024").get().toInt().also {
    require(it > 0 && it % 2 == 0) { "compukterCollectionReuseCount must be a positive even number" }
}
val collectionReuseDirectory = if (collectionReuseCount == 1024) "collection-reuse" else "collection-reuse-$collectionReuseCount"
val collectionReuseBenchmarkArtifacts = layout.buildDirectory.dir("generated/benchmarks/$collectionReuseDirectory")

tasks.register<Test>("generateCollectionReuseBenchmarkArtifacts") {
    description = "Compiles opt-in repeated collection reuse Guest workloads."
    group = "benchmark"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*collection reuse heap benchmark artifacts compile*")
    inputs.file(workerJar)
    inputs.property("collectionReuseCount", collectionReuseCount)
    outputs.dir(collectionReuseBenchmarkArtifacts)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.bench.collectionReuseCount", collectionReuseCount)
    systemProperty("compukter.bench.collectionReuseOutput", collectionReuseBenchmarkArtifacts.get().asFile.absolutePath)
}

val toStringConformanceArtifact = layout.buildDirectory.file("generated/conformance/to-string.cpkt")
val generateToStringConformanceArtifact = tasks.register<Test>("generateToStringConformanceArtifact") {
    description = "Compiles virtual toString and lazy Any assertion messages for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*toString dispatch and lazy Any messages preserve values and effects for vm execution*")
    inputs.file(workerJar)
    outputs.file(toStringConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.toStringArtifact", toStringConformanceArtifact.get().asFile.absolutePath)
}
val hashCodeConformanceArtifact = layout.buildDirectory.file("generated/conformance/hash-code.cpkt")
val hashCodeArrayConformanceArtifact = layout.buildDirectory.file("generated/conformance/hash-code-arrays.cpkt")
val generateHashCodeConformanceArtifact = tasks.register<Test>("generateHashCodeConformanceArtifact") {
    description = "Compiles virtual, scalar and data-class hashCode for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*hashCode values and virtual dispatch preserve equality and effects for vm execution*")
    inputs.file(workerJar)
    outputs.file(hashCodeConformanceArtifact)
    outputs.file(hashCodeArrayConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.hashCodeArtifact", hashCodeConformanceArtifact.get().asFile.absolutePath)
    systemProperty("compukter.vm.hashCodeArrayArtifact", hashCodeArrayConformanceArtifact.get().asFile.absolutePath)
}

val equalsConformanceArtifact = layout.buildDirectory.file("generated/conformance/equals.cpkt")
val generateEqualsConformanceArtifact = tasks.register<Test>("generateEqualsConformanceArtifact") {
    description = "Compiles virtual equals and generated data-class equality for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*virtual equals handles libraries data values nullable references and effects for vm execution*")
    inputs.file(workerJar)
    outputs.file(equalsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.equalsArtifact", equalsConformanceArtifact.get().asFile.absolutePath)
}

val randomConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-random.cpkt")
tasks.register<Test>("generateRandomConformanceArtifact") {
    description = "Compiles the Guest random generators and ranges for VM execution conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*random compiles reproducible generators ranges and stateful dispatch*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/random/main.kt")
    outputs.file(randomConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.randomArtifact", randomConformanceArtifact.get().asFile.absolutePath)
}

val mathConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-math.cpkt")
tasks.register<Test>("generateMathConformanceArtifact") {
    description = "Compiles the portable Guest math surface for VM execution conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*portable math compiles both widths library bodies and callable references*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/math/main.kt")
    outputs.file(mathConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.mathArtifact", mathConformanceArtifact.get().asFile.absolutePath)
}


val networkConformanceDirectory = layout.buildDirectory.dir("generated/conformance/network")
val generateNetworkConformanceArtifacts = tasks.register<Test>("generateNetworkConformanceArtifacts") {
    description = "Compiles binary point-to-point computer messaging and interruption programs."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*binary computer network programs lower for GameTest*")
    inputs.file(workerJar)
    outputs.dir(networkConformanceDirectory)
    val networkOutput = networkConformanceDirectory.get().asFile
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.networkArtifacts", networkOutput.absolutePath)
    doFirst {
        check(networkOutput.isDirectory || networkOutput.mkdirs()) { "Cannot create $networkOutput" }
    }
}

val frameTransportDirectory = layout.buildDirectory.dir("generated/conformance/frames")
tasks.register<Test>("generateFrameTransportArtifacts") {
    description = "Compiles the isolated VM frame transport fixtures."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*isolated frame transport programs*")
    inputs.file(workerJar)
    outputs.dir(frameTransportDirectory)
    val networkOutput = frameTransportDirectory.get().asFile
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.frameArtifacts", networkOutput.absolutePath)
    doFirst {
        check(networkOutput.isDirectory || networkOutput.mkdirs()) { "Cannot create $networkOutput" }
    }
}

val geometryConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-geometry.cpkt")
tasks.register<Test>("generateGeometryConformanceArtifact") {
    description = "Compiles reusable Guest vectors, aliases and rectangles for VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*stdlib geometry executes vector aliases arithmetic rectangles and rounding*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/geometry/main.kt")
    outputs.file(geometryConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.geometryArtifact", geometryConformanceArtifact.get().asFile.absolutePath)
}

val doubleGeometryConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-double-geometry.cpkt")
tasks.register<Test>("generateDoubleGeometryConformanceArtifact") {
    description = "Compiles Double vectors and distinct quaternion components for VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*Double geometry preserves precision normalization and quaternion identity*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/double-geometry/main.kt")
    outputs.file(doubleGeometryConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.doubleGeometryArtifact", doubleGeometryConformanceArtifact.get().asFile.absolutePath)
}

val matrixShapesConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-matrix-shapes.cpkt")
tasks.register<Test>("generateMatrixShapesConformanceArtifact") {
    description = "Compiles Matrix3f, Matrix3d and Matrix4d native kernels for VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*additional matrix shapes lower to typed native kernels*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/matrix-shapes/main.kt")
    outputs.file(matrixShapesConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.matrixShapesArtifact", matrixShapesConformanceArtifact.get().asFile.absolutePath)
}

val rotationsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-rotations.cpkt")
tasks.register<Test>("generateRotationsConformanceArtifact") {
    description = "Compiles spatial rotation interpolation, matrix conversion and numerical stability checks."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*spatial rotations preserve shortest arcs matrices and long chain stability*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/rotations/main.kt")
    outputs.file(rotationsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.rotationsArtifact", rotationsConformanceArtifact.get().asFile.absolutePath)
}

val generateTerminalOutputConformanceArtifact = tasks.register<Test>("generateTerminalOutputConformanceArtifact") {
    description = "Compiles scalar, sequence and ranged terminal output for native conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*terminal output preserves scalar sequence and buffer contracts*")
    inputs.file(workerJar)
    val artifact = layout.buildDirectory.file("generated/conformance/terminal-output.cpkt")
    outputs.file(artifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.terminal.output.artifact", artifact.get().asFile.absolutePath)
}

// Optional real-addon example gate: pass the bundle produced by Create's assembleCompuktersAddon.
tasks.register<Test>("compileCreateScadaExample") {
    group = "verification"
    description = "Compiles the tracked SCADA example against an actual Create addon bundle."
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*Create SCADA example compiles against the actual addon bundle*")
    val bundle = providers.gradleProperty("compuktersCreateGuestApiBundle")
    inputs.file(bundle)
    inputs.file(rootProject.file("examples/create-scada/src/main.kt"))
    inputs.file(workerJar)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    bundle.orNull?.let { systemProperty("compukters.createScadaBundle", file(it).absolutePath) }
}

val generateAddonValueResponsesConformanceArtifact = tasks.register<Test>("generateAddonValueResponsesConformanceArtifact") {
    description = "Compiles nested addon value responses and managed mixtures for VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*addon value responses preserve direct nested and managed layouts*")
    val artifact = layout.buildDirectory.file("generated/conformance/addon-values.cpkt")
    outputs.file(artifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.addon.values.artifact", artifact.get().asFile.absolutePath)
}

val displayUiConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-display-ui.cpkt")
tasks.register<Test>("generateDisplayUiConformanceArtifact") {
    group = "verification"
    description = "Compiles declarative display layout, pointer capture and callbacks."
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*declarative display UI preserves viewport layout capture and callback boundaries*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/display-ui/main.kt")
    outputs.file(displayUiConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.displayUiArtifact", displayUiConformanceArtifact.get().asFile.absolutePath)
}

tasks.register<Test>("compileRotatingCubeExample") {
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*cube slider example compiles against the canonical Guest platform*")
    inputs.file(workerJar)
    inputs.file(rootProject.file("examples/rotating-cube/src/main.kt"))
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
}

val contractsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-contracts.cpkt")
tasks.register<Test>("generateContractsConformanceArtifact") {
    group = "verification"
    description = "Compiles classic contract effects and definitely initialized local variables."
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*classic contracts preserve initialization conditional effects and compile time erasure*")
    inputs.file(workerJar)
    inputs.file("src/test/resources/kotlin/contracts/main.kt")
    outputs.file(contractsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.contractsArtifact", contractsConformanceArtifact.get().asFile.absolutePath)
}

// The boiler dashboard selects Create and Crafts & Additions together.
tasks.register<Test>("compileBoilerScadaExample") {
    group = "verification"
    description = "Compiles the complete boiler SCADA project against both actual addon bundles."
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*boiler SCADA example compiles against the actual addon bundles*")
    val create = providers.gradleProperty("compuktersCreateGuestApiBundle")
    val addition = providers.gradleProperty("compuktersCreateadditionGuestApiBundle")
    inputs.files(create, addition)
    inputs.dir(rootProject.file("examples/boiler-scada/src"))
    inputs.file(workerJar)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    create.orNull?.let { systemProperty("compukters.createScadaBundle", file(it).absolutePath) }
    addition.orNull?.let { systemProperty("compukters.createadditionScadaBundle", file(it).absolutePath) }
}

// Keep tracked Guest dashboard sources formatted without adding their host-only imports to tests.
tasks.withType<org.jmailen.gradle.kotlinter.tasks.ConfigurableKtLintTask>().configureEach {
    if (name == "formatKotlinTest" || name == "lintKotlinTest") {
        source(rootProject.fileTree("examples/boiler-scada/src") { include("**/*.kt") })
        source(file("src/test/resources/kotlin/boiler-control/ControllerScenarios.kt"))
        source(rootProject.fileTree("examples/orbital-prograde/src") { include("**/*.kt") })
        source(file("src/test/resources/kotlin/orbital-pointing/Scenarios.kt"))
        source(rootProject.fileTree("examples/rocket-ascent/src") { include("**/*.kt") })
        source(file("src/test/resources/kotlin/rocket-ascent/Scenarios.kt"))
        source(rootProject.fileTree("examples/rocket-landing/src") { include("**/*.kt") })
        source(fileTree("src/test/resources/kotlin/rocket-landing") { include("**/*.kt") })
    }
}

val boilerControlConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-boiler-control.cpkt")
tasks.register<Test>("generateBoilerControlConformanceArtifact") {
    description = "Compiles the shipped Guest boiler controller and its lifecycle and output interlock checks."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*boiler controller value records execute startup drainage cooldown and interlocks*")
    inputs.file(workerJar)
    inputs.file(rootProject.file("examples/boiler-scada/src/control/BoilerControl.kt"))
    inputs.file("src/test/resources/kotlin/boiler-control/ControllerScenarios.kt")
    outputs.file(boilerControlConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.boilerControlArtifact", boilerControlConformanceArtifact.get().asFile.absolutePath)
}

tasks.register<Test>("compilePidOneThrusterExample") {
    group = "verification"
    description = "Compiles the complete PID example against the actual Sable and Propulsion bundles."
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*PID example compiles against the actual addon bundles*")
    val sable = providers.gradleProperty("compuktersSableGuestApiBundle")
    val propulsion = providers.gradleProperty("compuktersPropulsionGuestApiBundle")
    inputs.files(sable, propulsion)
    inputs.dir(rootProject.file("examples/pid-one-thruster/src"))
    inputs.file(workerJar)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    sable.orNull?.let { systemProperty("compukters.sablePidBundle", file(it).absolutePath) }
    propulsion.orNull?.let { systemProperty("compukters.propulsionPidBundle", file(it).absolutePath) }
}

tasks.register<Test>("generateSequencesConformanceArtifact") {
    description = "Compiles lazy Guest sequence chains for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*sequences preserve lazy demand iterator state and nullable values*")
    inputs.file(workerJar)
    inputs.dir("src/test/resources/kotlin/sequences")
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    for (fixture in listOf("main", "signed", "unsigned")) {
        val artifact = layout.buildDirectory.file("generated/conformance/kotlin-sequences-$fixture.cpkt")
        outputs.file(artifact)
        systemProperty("compukter.vm.sequencesArtifact.$fixture", artifact.get().asFile.absolutePath)
    }
}

tasks.register<Test>("compileSpaceTelemetryExample") {
    group = "verification"
    description = "Compiles the space telemetry example against the actual Cosmonautics addon bundle."
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*space telemetry example compiles against the actual addon bundle*")
    val bundle = providers.gradleProperty("compuktersCosmonauticsGuestApiBundle")
    inputs.file(bundle)
    inputs.dir(rootProject.file("examples/space-telemetry/src"))
    inputs.file(workerJar)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    bundle.orNull?.let { systemProperty("compukters.cosmonauticsTelemetryBundle", file(it).absolutePath) }
}

tasks.register<Test>("compileCombinedAddonApis") {
    group = "verification"
    description = "Compiles the installed addon APIs together, including devices with repeated class names."
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*installed addon APIs with repeated device names compile together*")
    for (addon in listOf("Create", "Createaddition", "Sable", "Propulsion", "Cosmonautics")) {
        val bundle = providers.gradleProperty("compukters${addon}GuestApiBundle")
        inputs.file(bundle)
        bundle.orNull?.let { systemProperty("compukters.combinedBundle.${addon.lowercase()}", file(it).absolutePath) }
    }
    inputs.dir(rootProject.file("examples/space-telemetry/src"))
    inputs.file(workerJar)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
}

val sequenceBenchmarkArtifacts = layout.buildDirectory.dir("generated/benchmarks/sequences")
tasks.register<Test>("generateSequenceBenchmarkArtifacts") {
    description = "Compiles opt-in eager and lazy sequence workloads with matching checksums."
    group = "benchmark"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*sequence eager and lazy benchmark artifacts compile*")
    inputs.file(workerJar)
    outputs.dir(sequenceBenchmarkArtifacts)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.bench.sequencesOutput", sequenceBenchmarkArtifacts.get().asFile.absolutePath)
}

tasks.register<Test>("compileOrbitalProgradeExample") {
    group = "verification"
    description = "Compiles prograde guidance against the actual Cosmonautics, Sable and Propulsion bundles."
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*orbital prograde example compiles against the actual addon bundles*")
    val cosmonautics = providers.gradleProperty("compuktersCosmonauticsGuestApiBundle")
    val sable = providers.gradleProperty("compuktersSableGuestApiBundle")
    val propulsion = providers.gradleProperty("compuktersPropulsionGuestApiBundle")
    inputs.files(cosmonautics, sable, propulsion)
    inputs.dir(rootProject.file("examples/orbital-prograde/src"))
    inputs.file(workerJar)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    cosmonautics.orNull?.let { systemProperty("compukters.cosmonauticsTelemetryBundle", file(it).absolutePath) }
    sable.orNull?.let { systemProperty("compukters.sablePidBundle", file(it).absolutePath) }
    propulsion.orNull?.let { systemProperty("compukters.propulsionPidBundle", file(it).absolutePath) }
}

val orbitalPointingArtifact = layout.buildDirectory.file("generated/conformance/kotlin-orbital-pointing.cpkt")
tasks.register<Test>("generateOrbitalPointingConformanceArtifact") {
    group = "verification"
    description = "Compiles the shipped prograde controller and pure numerical feedback scenarios."
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*orbital pointing controller preserves torque signs damping and convergence*")
    inputs.file(rootProject.file("examples/orbital-prograde/src/PointingCommand.kt"))
    inputs.file("src/test/resources/kotlin/orbital-pointing/Scenarios.kt")
    inputs.file(workerJar)
    outputs.file(orbitalPointingArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.orbitalPointingArtifact", orbitalPointingArtifact.get().asFile.absolutePath)
}

tasks.register<Test>("compileRocketAscentExample") {
    group = "verification"
    description = "Compiles rocket ascent against the actual Cosmonautics, Sable and Propulsion bundles."
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*rocket ascent example compiles against the actual addon bundles*")
    val cosmonautics = providers.gradleProperty("compuktersCosmonauticsGuestApiBundle")
    val sable = providers.gradleProperty("compuktersSableGuestApiBundle")
    val propulsion = providers.gradleProperty("compuktersPropulsionGuestApiBundle")
    inputs.files(cosmonautics, sable, propulsion)
    inputs.dir(rootProject.file("examples/rocket-ascent/src"))
    inputs.file(workerJar)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    cosmonautics.orNull?.let { systemProperty("compukters.cosmonauticsTelemetryBundle", file(it).absolutePath) }
    sable.orNull?.let { systemProperty("compukters.sablePidBundle", file(it).absolutePath) }
    propulsion.orNull?.let { systemProperty("compukters.propulsionPidBundle", file(it).absolutePath) }
}

val rocketAscentArtifact = layout.buildDirectory.file("generated/conformance/kotlin-rocket-ascent.cpkt")
tasks.register<Test>("generateRocketAscentConformanceArtifact") {
    group = "verification"
    description = "Compiles the shipped ascent controller and bounded numerical feedback scenarios."
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*rocket ascent controller bounds feedback and handles space handoff*")
    inputs.file(rootProject.file("examples/rocket-ascent/src/AscentCommand.kt"))
    inputs.file("src/test/resources/kotlin/rocket-ascent/Scenarios.kt")
    inputs.file(workerJar)
    outputs.file(rocketAscentArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.rocketAscentArtifact", rocketAscentArtifact.get().asFile.absolutePath)
}

tasks.register<Test>("compileRocketLandingExample") {
    group = "verification"
    description = "Compiles rocket landing against the actual Cosmonautics, Sable and Propulsion bundles."
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*rocket landing example compiles against the actual addon bundles*")
    val cosmonautics = providers.gradleProperty("compuktersCosmonauticsGuestApiBundle")
    val sable = providers.gradleProperty("compuktersSableGuestApiBundle")
    val propulsion = providers.gradleProperty("compuktersPropulsionGuestApiBundle")
    inputs.files(cosmonautics, sable, propulsion)
    inputs.dir(rootProject.file("examples/rocket-landing/src"))
    inputs.file(workerJar)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    cosmonautics.orNull?.let { systemProperty("compukters.cosmonauticsTelemetryBundle", file(it).absolutePath) }
    sable.orNull?.let { systemProperty("compukters.sablePidBundle", file(it).absolutePath) }
    propulsion.orNull?.let { systemProperty("compukters.propulsionPidBundle", file(it).absolutePath) }
}

val rocketLandingArtifact = layout.buildDirectory.file("generated/conformance/kotlin-rocket-landing.cpkt")
tasks.register<Test>("generateRocketLandingConformanceArtifact") {
    group = "verification"
    description = "Compiles the shipped vertical flight controller and touchdown scenarios."
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*rocket landing controller executes bounded launch hold descent and touchdown*")
    inputs.dir(rootProject.file("examples/rocket-landing/src/control"))
    inputs.dir("src/test/resources/kotlin/rocket-landing")
    inputs.file(workerJar)
    outputs.file(rocketLandingArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.rocketLandingArtifact", rocketLandingArtifact.get().asFile.absolutePath)
}

val sumsConformanceArtifact = layout.buildDirectory.file("generated/conformance/kotlin-sums.cpkt")
tasks.register<Test>("generateSumsConformanceArtifact") {
    description = "Compiles numeric iterable sums for pinned VM conformance."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*numeric iterable sums preserve types order overflow and selector exits*")
    inputs.file(workerJar)
    outputs.file(sumsConformanceArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.vm.sumsArtifact", sumsConformanceArtifact.get().asFile.absolutePath)
}

val executionBenchmarkArtifacts = layout.buildDirectory.dir("generated/benchmarks/typed-execution")

tasks.register<Test>("generateExecutionBenchmarkArtifacts") {
    description = "Compiles opt-in Double arithmetic, PID and multi-field value workloads."
    group = "benchmark"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*typed execution benchmark artifacts compile*")
    inputs.file(workerJar)
    outputs.dir(executionBenchmarkArtifacts)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.bench.executionOutput", executionBenchmarkArtifacts.get().asFile.absolutePath)
}

val fleetCollectionArtifact = layout.buildDirectory.dir("generated/benchmarks/fleet-collections")

tasks.register<Test>("generateFleetCollectionArtifact") {
    description = "Compiles the opt-in mutable-object, ArrayList and IntArray fleet workload."
    group = "benchmark"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*collection fleet benchmark artifact compiles*")
    inputs.file(workerJar)
    inputs.file(rootProject.file("tools/benchmarks/guest/fleet-collections.kt"))
    outputs.dir(fleetCollectionArtifact)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukter.bench.fleetOutput", fleetCollectionArtifact.get().asFile.absolutePath)
}

val generateGuestLibraryPrototype = tasks.register<Test>("generateGuestLibraryPrototype") {
    description = "Compiles the IntelliJ prototype's executable addon MFVC library and its separate consumer."
    group = "verification"
    dependsOn(tasks.jar)
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*native addon library prototype executes MFVC methods against the real stdlib*")
    inputs.dir(rootProject.file("tools/intellij-guest-platform/fixture"))
    val output = layout.buildDirectory.dir("generated/conformance/guest-library-prototype")
    outputs.dir(output)
    systemProperty("compukters.worker.jar", workerJar.get().asFile.absolutePath)
    systemProperty("compukters.prototype.output", output.get().asFile.absolutePath)
}
