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

package ru.lazyhat.compukters.compiler.artifact.link

import ru.lazyhat.compukters.compiler.artifact.analysis.ExecutionStorage
import ru.lazyhat.compukters.compiler.artifact.analysis.HeapValueForwarding
import ru.lazyhat.compukters.compiler.artifact.analysis.ReferenceLiveness
import ru.lazyhat.compukters.compiler.artifact.analysis.SsaValues
import ru.lazyhat.compukters.compiler.artifact.analysis.TemporaryRegisters
import ru.lazyhat.compukters.compiler.artifact.analysis.hasHeterogeneousReferenceComparison
import ru.lazyhat.compukters.compiler.artifact.model.AbiVersion
import ru.lazyhat.compukters.compiler.artifact.model.ArrayStorage
import ru.lazyhat.compukters.compiler.artifact.model.Artifact
import ru.lazyhat.compukters.compiler.artifact.model.Block
import ru.lazyhat.compukters.compiler.artifact.model.BlockId
import ru.lazyhat.compukters.compiler.artifact.model.Capability
import ru.lazyhat.compukters.compiler.artifact.model.CapabilityId
import ru.lazyhat.compukters.compiler.artifact.model.Constant
import ru.lazyhat.compukters.compiler.artifact.model.ConstantId
import ru.lazyhat.compukters.compiler.artifact.model.DebugEntry
import ru.lazyhat.compukters.compiler.artifact.model.DebugEntryId
import ru.lazyhat.compukters.compiler.artifact.model.ExceptionEntry
import ru.lazyhat.compukters.compiler.artifact.model.Export
import ru.lazyhat.compukters.compiler.artifact.model.Field
import ru.lazyhat.compukters.compiler.artifact.model.FieldId
import ru.lazyhat.compukters.compiler.artifact.model.FieldRef
import ru.lazyhat.compukters.compiler.artifact.model.Function
import ru.lazyhat.compukters.compiler.artifact.model.FunctionId
import ru.lazyhat.compukters.compiler.artifact.model.FunctionRef
import ru.lazyhat.compukters.compiler.artifact.model.HashValueType
import ru.lazyhat.compukters.compiler.artifact.model.Import
import ru.lazyhat.compukters.compiler.artifact.model.ImportId
import ru.lazyhat.compukters.compiler.artifact.model.Instruction
import ru.lazyhat.compukters.compiler.artifact.model.Manifest
import ru.lazyhat.compukters.compiler.artifact.model.MetadataText
import ru.lazyhat.compukters.compiler.artifact.model.Module
import ru.lazyhat.compukters.compiler.artifact.model.ModuleId
import ru.lazyhat.compukters.compiler.artifact.model.ModuleKind
import ru.lazyhat.compukters.compiler.artifact.model.NominalType
import ru.lazyhat.compukters.compiler.artifact.model.SemanticFeature
import ru.lazyhat.compukters.compiler.artifact.model.StringId
import ru.lazyhat.compukters.compiler.artifact.model.StringValueType
import ru.lazyhat.compukters.compiler.artifact.model.TypeId
import ru.lazyhat.compukters.compiler.artifact.model.TypeRef
import ru.lazyhat.compukters.compiler.artifact.model.Utf16LiteralId
import ru.lazyhat.compukters.compiler.artifact.model.ValueType
import ru.lazyhat.compukters.compiler.artifact.model.hasStructuredHostResponse
import ru.lazyhat.compukters.compiler.artifact.model.hasValueHostResponse
import ru.lazyhat.compukters.compiler.artifact.model.usesUnsignedSemantics
import ru.lazyhat.compukters.compiler.artifact.pool.ConstantPoolBuilder
import ru.lazyhat.compukters.compiler.artifact.write.ArtifactWriteLimits
import ru.lazyhat.compukters.compiler.artifact.write.ArtifactWriteResult
import ru.lazyhat.compukters.compiler.artifact.write.ArtifactWriter
import ru.lazyhat.compukters.compiler.artifact.write.encodeTypeRef
import ru.lazyhat.compukters.compiler.artifact.write.instructionFixedCost

/** Links named library modules by semantic identity and removes every unreachable record. */
object LibraryModuleLinker {
    fun link(
        application: Artifact,
        libraries: Map<String, Module>,
    ): Artifact =
        validateLinked(
            linkInputs(
                application,
                libraries.mapValues { (_, module) ->
                    LibraryInput(module, application.capabilities.indices.associateWith { index -> index })
                },
            ),
        )

    fun link(
        application: Artifact,
        libraryArtifacts: List<Artifact>,
        preserveLibraryExports: Boolean = false,
        specializationNames: Set<String> = emptySet(),
        inferMinimumRuntimeAbi: Boolean = false,
    ): Artifact =
        validateLinked(linkArtifacts(application, libraryArtifacts, preserveLibraryExports, specializationNames, inferMinimumRuntimeAbi))

    fun link(
        application: Artifact,
        libraries: PreparedLibraryModules,
        preserveLibraryExports: Boolean = false,
        specializationNames: Set<String> = emptySet(),
        inferMinimumRuntimeAbi: Boolean = false,
    ): Artifact =
        validateLinked(
            linkArtifacts(application, libraries.artifacts, preserveLibraryExports, specializationNames, inferMinimumRuntimeAbi, libraries),
        )

    /** Encodes the linked executable once, preserving both ordinary linker and caller resource ceilings. */
    fun linkAndWrite(
        application: Artifact,
        libraries: PreparedLibraryModules,
        limits: ArtifactWriteLimits = ArtifactWriteLimits(),
        preserveLibraryExports: Boolean = false,
        specializationNames: Set<String> = emptySet(),
        inferMinimumRuntimeAbi: Boolean = false,
    ): ArtifactWriteResult =
        ArtifactWriter.write(
            linkArtifacts(application, libraries.artifacts, preserveLibraryExports, specializationNames, inferMinimumRuntimeAbi, libraries),
            limits.withinLinkerLimits(),
        )

    private fun validateLinked(linked: Artifact): Artifact {
        when (val write = ArtifactWriter.write(linked)) {
            is ArtifactWriteResult.Success -> {}

            is ArtifactWriteResult.Failure -> {
                throw IllegalArgumentException(
                    "linked artifact is invalid: ${write.errors.joinToString { "${it.location}: ${it.detail}" }}",
                )
            }
        }
        return linked
    }

    private fun linkArtifacts(
        application: Artifact,
        libraryArtifacts: List<Artifact>,
        preserveLibraryExports: Boolean,
        specializationNames: Set<String>,
        inferMinimumRuntimeAbi: Boolean,
        prepared: PreparedLibraryModules? = null,
    ): Artifact {
        val hashes = ModuleSemanticHashes(prepared)
        val canonical =
            LibrarySpecializations.reuse(
                application,
                libraryArtifacts,
                specializationNames,
                definitionModule = if (preserveLibraryExports) application.modules.indexOfFirst { it.kind == ModuleKind.LIBRARY } else 0,
                hashes = hashes,
                exports = ModuleExportIndexes(prepared),
            )
        val applicationModule = canonical.modules.single { it.kind == ModuleKind.APPLICATION }
        val applicationCapabilities =
            canonical.capabilities
                .map { capability -> capabilityIdentity(capability, applicationModule) }
                .withIndex()
                .associate { (index, identity) -> identity to index }
        require(applicationCapabilities.size == application.capabilities.size) { "application contains duplicate capability descriptors" }
        val seen = canonical.modules.mapTo(mutableSetOf()) { hashes[it].hex() }
        val libraries = linkedMapOf<String, LibraryInput>()
        libraryArtifacts.forEach { artifact ->
            val descriptorModule = artifact.modules.single { it.kind == ModuleKind.APPLICATION }
            val capabilityIds =
                artifact.capabilities
                    .mapIndexedNotNull { index, capability ->
                        val identity = capabilityIdentity(capability, descriptorModule)
                        applicationCapabilities[identity]?.let { applicationId -> index to applicationId }
                    }.toMap()
            artifact.modules.filter { it.kind == ModuleKind.LIBRARY }.forEach { module ->
                val hash = hashes[module].hex()
                if (seen.add(hash)) libraries[hash] = LibraryInput(module, capabilityIds)
            }
        }
        return linkInputs(canonical, libraries, preserveLibraryExports, inferMinimumRuntimeAbi, hashes)
    }

    private fun linkInputs(
        application: Artifact,
        libraries: Map<String, LibraryInput>,
        preserveLibraryExports: Boolean = false,
        inferMinimumRuntimeAbi: Boolean = false,
        hashes: ModuleSemanticHashes = ModuleSemanticHashes(),
    ): Artifact {
        require(application.modules.count { it.kind == ModuleKind.APPLICATION } == 1) {
            "link input must contain exactly one application module"
        }
        libraries.forEach { (name, library) -> require(library.module.kind == ModuleKind.LIBRARY) { "$name is not a library module" } }
        val external =
            libraries.entries
                .sortedWith(
                    compareBy<Map.Entry<String, LibraryInput>>(
                        { moduleName(it.value.module) },
                        { hashes[it.value.module].hex() },
                    ),
                ).map(Map.Entry<String, LibraryInput>::value)
        val combined = application.copy(modules = application.modules + external.map(LibraryInput::module))
        val capabilityIds =
            List(application.modules.size) {
                application.capabilities.indices.associateWith { index -> index }
            } + external.map(LibraryInput::capabilityIds)
        require(
            combined.modules
                .map { hashes[it] }
                .distinctBy(ByteArray::hex)
                .size == combined.modules.size,
        ) {
            "link input contains duplicate module semantic identities"
        }
        val reachability = ReachabilityGraph(combined, capabilityIds, hashes).analyze(preserveLibraryExports)
        val selected =
            combined.modules.indices.filter { index ->
                val module = combined.modules[index]
                module.kind == ModuleKind.APPLICATION || reachability.modules[index].hasDefinitions()
            }
        val applicationIndex = selected.single { combined.modules[it].kind == ModuleKind.APPLICATION }
        require(
            application.entry.module.value
                .toInt() == applicationIndex,
        ) { "entry function must belong to the application module" }
        val ordered =
            listOf(applicationIndex) +
                selected
                    .filter { it != applicationIndex }
                    .sortedWith(
                        compareBy(
                            { if (preserveLibraryExports && it == 1) 0 else 1 },
                            { moduleName(combined.modules[it]) },
                            { hashes[combined.modules[it]].hex() },
                        ),
                    )
        val moduleIds = ordered.withIndex().associate { (new, old) -> old to new }
        val capabilityMap = reachability.capabilities.withIndex().associate { (new, old) -> old to new }
        val relocations =
            ordered.associateWith { old ->
                ModuleRelocation(
                    reachability.relocationSources[old],
                    reachability.modules[old],
                    capabilityIds[old]
                        .mapNotNull { (localId, applicationId) ->
                            capabilityMap[applicationId]?.let { relocated -> localId to relocated }
                        }.toMap(),
                    canonicalImportOrder(
                        reachability.relocationSources[old],
                        old,
                        reachability.modules[old],
                        moduleIds,
                        reachability.importTargets,
                    ),
                )
            }
        val relocated =
            ordered.map { old ->
                relocateModule(
                    reachability.relocationSources[old],
                    old,
                    requireNotNull(relocations[old]),
                    moduleIds,
                    reachability.importTargets,
                )
            }
        val baseModules =
            ordered.associateWith { old ->
                val index = moduleIds.getValue(old)
                val forwarded =
                    HeapValueForwarding.lower(relocated[index]) { type ->
                        (resolveLinkedType(relocated, index, type) as? NominalType.Array)?.storage
                    }
                TemporaryRegisters.compact(SsaValues.lower(forwarded))
            }
        val completed = mutableMapOf<Int, Module>()
        val active = mutableSetOf<Int>()

        fun complete(old: Int): Module {
            completed[old]?.let { return it }
            require(active.add(old)) { "library module dependency cycle reaches ${moduleName(combined.modules[old])}" }
            val source = requireNotNull(baseModules[old])
            val relocation = requireNotNull(relocations[old])
            val imports =
                relocation.imports.oldIndices.mapIndexed { newIndex, oldImport ->
                    val target =
                        requireNotNull(reachability.importTargets[old to oldImport]) { "reachable import $old:$oldImport has no target" }
                    source.imports[newIndex].copy(targetModuleHash = hashes[complete(target)])
                }
            active.remove(old)
            return source.copy(imports = imports).also { completed[old] = it }
        }
        val modules = ordered.map(::complete)
        val applicationRelocation = requireNotNull(relocations[applicationIndex])
        val capabilities =
            reachability.capabilities.map { old ->
                val capability = application.capabilities.getOrNull(old) ?: error("capability $old is absent")
                relocateCapability(capability, applicationRelocation)
            }
        val entry =
            application.entry.copy(
                module =
                    ModuleId.of(
                        requireNotNull(
                            moduleIds[
                                application.entry.module.value
                                    .toInt(),
                            ],
                        ).toUInt(),
                    ),
                function = applicationRelocation.function(application.entry.function),
            )
        val features = semanticFeatures(modules, capabilities)
        // Compiler-generated requirements can shrink after specialization reuse
        // and dead-code removal. Explicit caller-declared floors remain the default.
        val minimumRuntimeAbi =
            minimumRuntimeAbi(if (inferMinimumRuntimeAbi) AbiVersion(1u, 0u) else application.minimumRuntimeAbi, modules)
        val maximumBlockCost =
            modules
                .asSequence()
                .flatMap { module ->
                    module.blocks.asSequence().map { block ->
                        block.instructions.sumOf { instruction ->
                            instructionFixedCost(instruction, module.functions[block.owner.value.toInt()].values).toLong()
                        }
                    }
                }.maxOrNull()
                ?.toUInt()
                ?: 0u
        val manifest =
            application.manifest.withLinkedRequirements(
                ExecutionStorage.requiredStackBytes(modules, application.manifest.maximumCallDepth),
                maximumBlockCost,
            )
        val linked =
            ReferenceLiveness.derive(
                application.copy(
                    minimumRuntimeAbi = minimumRuntimeAbi,
                    semanticFeatures = features,
                    manifest = manifest,
                    entry = entry,
                    modules = modules,
                    capabilities = capabilities,
                ),
            )
        return linked
    }
}

private data class LibraryInput(
    val module: Module,
    val capabilityIds: Map<Int, Int>,
)

private data class CapabilityIdentity(
    val namespace: String,
    val name: String,
    val abi: AbiVersion,
    val required: Boolean,
    val operationCount: UInt,
)

private fun capabilityIdentity(
    capability: Capability,
    descriptorModule: Module,
): CapabilityIdentity =
    CapabilityIdentity(
        descriptorModule.strings[capability.namespace.value.toInt()].toString(),
        descriptorModule.strings[capability.name.value.toInt()].toString(),
        capability.abi,
        capability.required,
        capability.operationCount,
    )

private fun minimumRuntimeAbi(
    declared: AbiVersion,
    modules: List<Module>,
): AbiVersion {
    var required = declared
    // Canonical String's CharSequence implementation narrows subSequence's reference result.
    if (modules.any { module ->
            module.types.any { type ->
                type is NominalType.Interface && module.strings[type.name.value.toInt()].toString() == "kotlin.CharSequence"
            }
        }
    ) {
        required = maxOf(required, AbiVersion(1u, 18u))
    }
    if (hasRootSuperclassMethods(modules)) required = maxOf(required, AbiVersion(1u, 10u))
    if (modules.any { module -> module.blocks.any { block -> block.instructions.any { it.usesUnsignedSemantics() } } }) {
        required = maxOf(required, AbiVersion(1u, 14u))
    }
    if (modules.any { module -> module.types.any { it is NominalType.InlineValue } }) required = maxOf(required, AbiVersion(1u, 15u))
    if (modules.any { module -> module.types.any { it is NominalType.Array && it.storage != ArrayStorage.NATURAL } }) {
        required = maxOf(required, AbiVersion(1u, 14u))
    }
    if (modules.hasValueHostResponse()) required = maxOf(required, AbiVersion(1u, 20u))
    if (modules.any { it.hasStructuredHostResponse() }) required = maxOf(required, AbiVersion(1u, 13u))
    if (modules.any { module -> module.types.any { it is NominalType.Class && it.runtimeExceptionKind != null } }) {
        required = maxOf(required, AbiVersion(1u, 9u))
    }
    if (modules.any { it.hasHeterogeneousReferenceComparison() }) required = maxOf(required, AbiVersion(1u, 6u))
    if (modules.any { module -> module.types.any { it is NominalType.Class && it.throwableRoot } }) {
        required = maxOf(required, AbiVersion(1u, 8u))
    }
    if (modules.any { module -> module.types.any { it is NominalType.Array && it.superType != null } }) {
        required = maxOf(required, AbiVersion(1u, 7u))
    }
    modules.asSequence().flatMap { module -> module.blocks.asSequence() }.flatMap { block -> block.instructions.asSequence() }.forEach {
        when (it) {
            is Instruction.MatrixMath -> {
                required = maxOf(required, AbiVersion(1u, it.operation.runtimeMinor))
            }

            is Instruction.MathUnary, is Instruction.MathBinary -> {
                required = maxOf(required, AbiVersion(1u, 16u))
            }

            is Instruction.ArrayCopy -> {
                required = maxOf(required, AbiVersion(1u, 5u))
            }

            is Instruction.ValueHash -> {
                required = maxOf(required, if (it.type == HashValueType.F64) AbiVersion(1u, 12u) else AbiVersion(1u, 11u))
            }

            is Instruction.StringValueOf -> {
                when (it.type) {
                    StringValueType.REFERENCE -> {
                        required = maxOf(required, AbiVersion(1u, 10u))
                    }

                    StringValueType.F64 -> {
                        required = maxOf(required, AbiVersion(1u, 12u))
                    }

                    StringValueType.F32 -> {
                        required = maxOf(required, AbiVersion(1u, 4u))
                    }

                    StringValueType.I64 -> {
                        required = maxOf(required, AbiVersion(1u, 3u))
                    }

                    else -> {}
                }
            }

            is Instruction.ChannelCreate,
            is Instruction.ChannelSend,
            is Instruction.ChannelReceive,
            -> {
                required = maxOf(required, AbiVersion(1u, 2u))
            }

            is Instruction.TaskSpawn,
            is Instruction.TaskJoin,
            -> {
                required = maxOf(required, AbiVersion(1u, 1u))
            }

            else -> {}
        }
    }
    return required
}

private fun hasRootSuperclassMethods(modules: List<Module>): Boolean =
    modules.withIndex().any { (moduleIndex, module) ->
        module.types.any { type ->
            val parent =
                when (type) {
                    is NominalType.Array -> type.superType
                    is NominalType.Class -> type.superType.takeIf { type.throwableRoot || type.runtimeExceptionKind != null }
                    else -> null
                }
            val parentType = parent?.let { resolveLinkedType(modules, moduleIndex, it) } as? NominalType.Class
            parentType != null && parentType.methodCount != 0u
        }
    }

private fun resolveLinkedType(
    modules: List<Module>,
    moduleIndex: Int,
    type: TypeRef,
): NominalType =
    when (type) {
        is TypeRef.Local -> {
            modules[moduleIndex].types[type.id.value.toInt()]
        }

        is TypeRef.Imported -> {
            val module = modules[moduleIndex]
            val import = module.imports[type.id.value.toInt()]
            require(import.kind == ru.lazyhat.compukters.compiler.artifact.model.SymbolKind.TYPE) { "type refers to a non-type import" }
            val target = modules[import.targetModule.value.toInt()]
            val name = module.strings[import.targetName.value.toInt()]
            val export = target.exports.single { it.kind == import.kind && target.strings[it.name.value.toInt()] == name }
            target.types[export.localSymbol.toInt()]
        }
    }

private fun Manifest.withLinkedRequirements(
    requiredStackBytes: UInt,
    requiredMaximumBlockCost: UInt,
): Manifest =
    Manifest(
        requiredHeapBytes = requiredHeapBytes,
        requiredStackBytes = requiredStackBytes,
        maximumCoroutines = maximumCoroutines,
        maximumCallDepth = maximumCallDepth,
        maximumHostRequests = maximumHostRequests,
        maximumEvents = maximumEvents,
        maximumBlockCost = maxOf(maximumBlockCost, requiredMaximumBlockCost),
        minimumSliceCost = maxOf(minimumSliceCost, requiredMaximumBlockCost),
        compilerAbi = compilerAbi,
        platformAbi = platformAbi,
        maximumChannels = maximumChannels,
        maximumChannelValues = maximumChannelValues,
    )

private data class DenseIds(
    val oldIndices: List<Int>,
) {
    private val byOld = oldIndices.withIndex().associate { (new, old) -> old to new }

    fun get(
        old: Int,
        kind: String,
    ): Int = requireNotNull(byOld[old]) { "reachable $kind $old was not relocated" }
}

private class ModuleRelocation(
    module: Module,
    reachable: ModuleReachability,
    private val capabilityMap: Map<Int, Int>,
    importOrder: List<Int>,
) {
    val strings = DenseIds(reachable.strings.toList())
    val literals = DenseIds(reachable.literals.toList())
    val types = DenseIds(reachable.types.toList())

    // Literal IDs are encoded little-endian; compacting them can change constant byte order.
    val constants =
        run {
            val pool = ConstantPoolBuilder()
            val keys = reachable.constants.associateWith { old -> pool.intern(relocateConstant(module.constants[old], this)) }
            val frozen = pool.freeze()
            DenseIds(reachable.constants.sortedBy { old -> frozen.idOf(keys.getValue(old)).value })
        }
    val imports = DenseIds(importOrder)
    val exports = DenseIds(reachable.exports.toList())
    val fields = DenseIds(reachable.fields.toList())
    val functions = DenseIds(reachable.functions.toList())
    val blocks = DenseIds(reachable.blocks.toList())
    val exceptions = DenseIds(reachable.exceptions.toList())
    val debug = DenseIds(reachable.debug.toList())

    fun string(id: StringId) = StringId.of(strings.get(id.value.toInt(), "string").toUInt())

    fun type(id: TypeId) = TypeId.of(types.get(id.value.toInt(), "type").toUInt())

    fun function(id: FunctionId) = FunctionId.of(functions.get(id.value.toInt(), "function").toUInt())

    fun field(id: FieldId) = FieldId.of(fields.get(id.value.toInt(), "field").toUInt())

    fun block(id: BlockId) = BlockId.of(blocks.get(id.value.toInt(), "block").toUInt())

    fun import(id: ImportId) = ImportId.of(imports.get(id.value.toInt(), "import").toUInt())

    fun constant(id: ConstantId) = ConstantId.of(constants.get(id.value.toInt(), "constant").toUInt())

    fun literal(id: Utf16LiteralId) = Utf16LiteralId.of(literals.get(id.value.toInt(), "literal").toUInt())

    fun debug(id: DebugEntryId) = DebugEntryId.of(debug.get(id.value.toInt(), "debug").toUInt())

    fun capability(id: CapabilityId) = CapabilityId.of(requireNotNull(capabilityMap[id.value.toInt()]).toUInt())

    fun type(ref: TypeRef): TypeRef =
        when (ref) {
            is TypeRef.Local -> TypeRef.Local(type(ref.id))
            is TypeRef.Imported -> TypeRef.Imported(import(ref.id))
        }

    fun value(value: ValueType): ValueType =
        when (value) {
            is ValueType.Ref -> value.copy(type = type(value.type))
            is ValueType.Inline -> value.copy(type = type(value.type))
            else -> value
        }

    fun function(ref: FunctionRef): FunctionRef =
        when (ref) {
            is FunctionRef.Local -> FunctionRef.Local(function(ref.id))
            is FunctionRef.Imported -> FunctionRef.Imported(import(ref.id))
        }

    fun field(ref: FieldRef): FieldRef =
        when (ref) {
            is FieldRef.Local -> FieldRef.Local(field(ref.id))
            is FieldRef.Imported -> FieldRef.Imported(import(ref.id))
        }
}

private fun canonicalImportOrder(
    module: Module,
    oldModule: Int,
    reachable: ModuleReachability,
    moduleIds: Map<Int, Int>,
    importTargets: Map<Pair<Int, Int>, Int>,
): List<Int> {
    val typeIds = DenseIds(reachable.types.toList())
    val primaryComparator =
        compareBy<Int>(
            { oldImport ->
                val target = requireNotNull(importTargets[oldModule to oldImport])
                requireNotNull(moduleIds[target])
            },
            { oldImport -> module.imports[oldImport].kind.ordinal },
            { oldImport ->
                val targetName = module.imports[oldImport].targetName
                module.strings[targetName.value.toInt()]
            },
        )
    var order = reachable.imports.sortedWith(primaryComparator)
    repeat(order.size + 1) {
        val importIds = DenseIds(order)
        val next =
            reachable.imports.sortedWith(
                primaryComparator.thenBy { oldImport ->
                    when (val signature = module.imports[oldImport].expectedSignature) {
                        is TypeRef.Local -> typeIds.get(signature.id.value.toInt(), "type").toUInt()
                        is TypeRef.Imported -> importIds.get(signature.id.value.toInt(), "import").toUInt() or 0x8000_0000u
                    }
                },
            )
        if (next == order) return order
        order = next
    }
    error("canonical import relocation did not converge for module $oldModule")
}

private fun relocateModule(
    module: Module,
    oldModule: Int,
    ids: ModuleRelocation,
    moduleIds: Map<Int, Int>,
    importTargets: Map<Pair<Int, Int>, Int>,
): Module {
    val strings = ids.strings.oldIndices.map(module.strings::get)
    val exports =
        ids.exports.oldIndices
            .map { relocateExport(module.exports[it], ids) }
            .sortedWith { left, right -> compareExports(strings, left, right) }
    return Module(
        name = ids.string(module.name),
        kind = module.kind,
        strings = strings,
        utf16Literals = ids.literals.oldIndices.map(module.utf16Literals::get),
        types = ids.types.oldIndices.map { relocateType(module.types[it], ids) },
        constants = ids.constants.oldIndices.map { relocateConstant(module.constants[it], ids) },
        imports =
            ids.imports.oldIndices.map { oldImport ->
                val import = module.imports[oldImport]
                val target = requireNotNull(importTargets[oldModule to oldImport])
                import.copy(
                    targetModule = ModuleId.of(requireNotNull(moduleIds[target]).toUInt()),
                    targetName = ids.string(import.targetName),
                    expectedSignature = ids.type(import.expectedSignature),
                    targetModuleHash = ByteArray(32),
                )
            },
        exports = exports,
        fields = ids.fields.oldIndices.map { relocateField(module.fields[it], ids) },
        functions = ids.functions.oldIndices.map { relocateFunction(module.functions[it], ids) },
        blocks = ids.blocks.oldIndices.map { relocateBlock(module.blocks[it], ids) },
        exceptions = ids.exceptions.oldIndices.map { relocateException(module.exceptions[it], ids) },
        debug = ids.debug.oldIndices.map { relocateDebug(module.debug[it], ids) },
    )
}

private fun compareExports(
    strings: List<MetadataText>,
    left: Export,
    right: Export,
): Int {
    val kind = left.kind.ordinal.compareTo(right.kind.ordinal)
    if (kind != 0) return kind
    val name =
        compareUnsignedBytes(
            strings[left.name.value.toInt()].toByteArray(),
            strings[right.name.value.toInt()].toByteArray(),
        )
    if (name != 0) return name
    return encodeTypeRef(left.signature).compareTo(encodeTypeRef(right.signature))
}

private fun compareUnsignedBytes(
    left: ByteArray,
    right: ByteArray,
): Int {
    repeat(minOf(left.size, right.size)) { index ->
        val compared = (left[index].toInt() and 0xff).compareTo(right[index].toInt() and 0xff)
        if (compared != 0) return compared
    }
    return left.size.compareTo(right.size)
}

private fun relocateType(
    type: NominalType,
    ids: ModuleRelocation,
): NominalType =
    when (type) {
        is NominalType.InlineValue -> {
            type.copy(name = ids.string(type.name), components = type.components.map(ids::value))
        }

        is NominalType.Array -> {
            type.copy(name = ids.string(type.name), element = ids.value(type.element), superType = type.superType?.let(ids::type))
        }

        is NominalType.Function -> {
            type.copy(name = ids.string(type.name), result = ids.value(type.result), parameters = type.parameters.map(ids::value))
        }

        is NominalType.Class -> {
            val (methodStart, methodCount) = relocateMethods(type.methodStart, type.methodCount, ids.functions)
            type.copy(
                name = ids.string(type.name),
                superType = type.superType?.let(ids::type),
                interfaces = type.interfaces.map(ids::type).sortedBy(::encodeTypeRef),
                fieldStart = relocateStart(type.fieldStart, type.fieldCount, ids.fields, "field"),
                methodStart = methodStart,
                methodCount = methodCount,
                initializer = type.initializer?.let(ids::function),
            )
        }

        is NominalType.Interface -> {
            val (methodStart, methodCount) = relocateMethods(type.methodStart, type.methodCount, ids.functions)
            type.copy(
                name = ids.string(type.name),
                superType = type.superType?.let(ids::type),
                interfaces = type.interfaces.map(ids::type).sortedBy(::encodeTypeRef),
                methodStart = methodStart,
                methodCount = methodCount,
            )
        }
    }

private fun relocateConstant(
    constant: Constant,
    ids: ModuleRelocation,
): Constant = if (constant is Constant.StringLiteral) constant.copy(literal = ids.literal(constant.literal)) else constant

private fun relocateExport(
    export: Export,
    ids: ModuleRelocation,
): Export =
    export.copy(
        name = ids.string(export.name),
        localSymbol =
            when (export.kind) {
                ru.lazyhat.compukters.compiler.artifact.model.SymbolKind.TYPE -> {
                    ids.types.get(export.localSymbol.toInt(), "type")
                }

                ru.lazyhat.compukters.compiler.artifact.model.SymbolKind.FUNCTION -> {
                    ids.functions.get(
                        export.localSymbol.toInt(),
                        "function",
                    )
                }

                ru.lazyhat.compukters.compiler.artifact.model.SymbolKind.FIELD -> {
                    ids.fields.get(export.localSymbol.toInt(), "field")
                }
            }.toUInt(),
        signature = ids.type(export.signature),
    )

private fun relocateField(
    field: Field,
    ids: ModuleRelocation,
): Field = field.copy(owner = ids.type(field.owner), name = ids.string(field.name), type = ids.value(field.type))

private fun relocateFunction(
    function: Function,
    ids: ModuleRelocation,
): Function =
    function.copy(
        owner = function.owner?.let(ids::type),
        name = ids.string(function.name),
        signature = ids.type(function.signature),
        values = function.values.map { it.copy(semanticType = ids.value(it.semanticType)) },
        firstBlock = BlockId.of(relocateStart(function.firstBlock.value, function.blockCount, ids.blocks, "block")),
        firstException = relocateStart(function.firstException, function.exceptionCount, ids.exceptions, "exception"),
        safepointRoots = function.safepointRoots.map { it.copy(block = ids.block(it.block)) },
    )

private fun relocateBlock(
    block: Block,
    ids: ModuleRelocation,
): Block = block.copy(owner = ids.function(block.owner), instructions = block.instructions.map { relocateInstruction(it, ids) })

private fun relocateException(
    exception: ExceptionEntry,
    ids: ModuleRelocation,
): ExceptionEntry =
    exception.copy(
        owner = ids.function(exception.owner),
        firstProtectedBlock = ids.block(exception.firstProtectedBlock),
        catchType = exception.catchType?.let(ids::type),
        handlerBlock = ids.block(exception.handlerBlock),
    )

private fun relocateDebug(
    debug: DebugEntry,
    ids: ModuleRelocation,
): DebugEntry =
    debug.copy(
        function = ids.function(debug.function),
        block = ids.block(debug.block),
        inlineParent = debug.inlineParent?.let(ids::debug),
    )

private fun relocateInstruction(
    instruction: Instruction,
    ids: ModuleRelocation,
): Instruction =
    when (instruction) {
        is Instruction.Const -> {
            instruction.copy(constant = ids.constant(instruction.constant))
        }

        is Instruction.NewObject -> {
            instruction.copy(type = ids.type(instruction.type))
        }

        is Instruction.NewArray -> {
            instruction.copy(type = ids.type(instruction.type))
        }

        is Instruction.FieldGet -> {
            instruction.copy(field = ids.field(instruction.field))
        }

        is Instruction.FieldSet -> {
            instruction.copy(field = ids.field(instruction.field))
        }

        is Instruction.StaticGet -> {
            instruction.copy(field = ids.field(instruction.field))
        }

        is Instruction.StaticSet -> {
            instruction.copy(field = ids.field(instruction.field))
        }

        is Instruction.IsType -> {
            instruction.copy(type = ids.type(instruction.type))
        }

        is Instruction.CheckedCast -> {
            instruction.copy(type = ids.type(instruction.type))
        }

        is Instruction.Call -> {
            Instruction.Call(instruction.destination, ids.function(instruction.function), instruction.arguments)
        }

        is Instruction.CallVirtual -> {
            Instruction.CallVirtual(instruction.destination, ids.function(instruction.function), instruction.arguments)
        }

        is Instruction.CallInterface -> {
            Instruction.CallInterface(instruction.destination, ids.function(instruction.function), instruction.arguments)
        }

        is Instruction.CallSuspend -> {
            Instruction.CallSuspend(
                instruction.destination,
                ids.function(instruction.function),
                instruction.arguments,
                ids.block(instruction.resumeBlock),
            )
        }

        is Instruction.TaskSpawn -> {
            Instruction.TaskSpawn(
                instruction.destination,
                ids.function(instruction.function),
                instruction.arguments,
            )
        }

        is Instruction.TaskJoin -> {
            instruction.copy(resumeBlock = ids.block(instruction.resumeBlock))
        }

        is Instruction.ChannelCreate -> {
            instruction
        }

        is Instruction.ChannelSend -> {
            instruction.copy(resumeBlock = ids.block(instruction.resumeBlock))
        }

        is Instruction.ChannelReceive -> {
            instruction.copy(resumeBlock = ids.block(instruction.resumeBlock))
        }

        is Instruction.CapabilityCallSync -> {
            Instruction.CapabilityCallSync(
                instruction.destination,
                ids.capability(instruction.capability),
                instruction.operation,
                instruction.arguments,
            )
        }

        is Instruction.CapabilityCallAsync -> {
            Instruction.CapabilityCallAsync(
                instruction.destination,
                ids.capability(instruction.capability),
                instruction.operation,
                instruction.arguments,
                ids.block(instruction.resumeBlock),
            )
        }

        is Instruction.Jump -> {
            instruction.copy(target = ids.block(instruction.target))
        }

        is Instruction.Branch -> {
            instruction.copy(trueTarget = ids.block(instruction.trueTarget), falseTarget = ids.block(instruction.falseTarget))
        }

        else -> {
            instruction
        }
    }

private fun relocateCapability(
    capability: Capability,
    ids: ModuleRelocation,
): Capability = capability.copy(namespace = ids.string(capability.namespace), name = ids.string(capability.name))

private fun relocateMethods(
    start: UInt,
    count: UInt,
    ids: DenseIds,
): Pair<UInt, UInt> {
    val end = start.toLong() + count.toLong()

    fun lowerBound(value: Long): Int = ids.oldIndices.binarySearch(value.toInt()).let { if (it < 0) -it - 1 else it }
    require(end <= Int.MAX_VALUE) { "method range is too large" }
    val selected = ids.oldIndices.subList(lowerBound(start.toLong()), lowerBound(end))
    if (selected.isEmpty()) return 0u to 0u
    val first = ids.get(selected.first(), "method")
    require(selected.withIndex().all { (offset, old) -> ids.get(old, "method") == first + offset }) {
        "relocated methods are not contiguous"
    }
    return first.toUInt() to selected.size.toUInt()
}

private fun relocateStart(
    start: UInt,
    count: UInt,
    ids: DenseIds,
    kind: String,
): UInt = if (count == 0u) 0u else ids.get(start.toInt(), kind).toUInt()

private fun semanticFeatures(
    modules: List<Module>,
    capabilities: List<Capability>,
): Set<SemanticFeature> =
    buildSet {
        if (modules.any {
                it.exceptions.isNotEmpty() ||
                    it.blocks.any { block -> block.instructions.any { instruction -> instruction is Instruction.Throw } }
            }
        ) {
            add(SemanticFeature.EXCEPTIONS)
        }
        if (modules.any { module ->
                module.functions.any { ru.lazyhat.compukters.compiler.artifact.model.FunctionFlag.SUSPENDING in it.flags } ||
                    module.blocks.any { block ->
                        block.instructions.any {
                            it is Instruction.CallSuspend ||
                                it is Instruction.TaskSpawn ||
                                it is Instruction.TaskJoin ||
                                it is Instruction.ChannelSend ||
                                it is Instruction.ChannelReceive
                        }
                    }
            }
        ) {
            add(SemanticFeature.COROUTINES)
        }
        if (modules.any { it.imports.isNotEmpty() }) add(SemanticFeature.MODULE_IMPORTS)
        if (modules.any { module ->
                module.blocks.any { block ->
                    block.instructions.any { it is Instruction.ArrayCopy }
                }
            }
        ) {
            add(SemanticFeature.ARRAY_COPY)
        }
        if (capabilities.isNotEmpty()) add(SemanticFeature.CAPABILITIES)
        if (modules.any { module ->
                module.blocks.any { block ->
                    block.instructions.any {
                        it is Instruction.ChannelCreate ||
                            it is Instruction.ChannelSend ||
                            it is Instruction.ChannelReceive
                    }
                }
            }
        ) {
            add(SemanticFeature.CHANNELS)
        }
    }

private fun ModuleReachability.hasDefinitions(): Boolean =
    types.isNotEmpty() || fields.isNotEmpty() || functions.isNotEmpty() || imports.isNotEmpty() || exports.isNotEmpty()

private fun moduleName(module: Module): String =
    module.strings.getOrNull(module.name.value.toInt())?.toString() ?: error("module name is invalid")

private fun ByteArray.hex(): String = joinToString(separator = "") { "%02x".format(it) }

private fun ArtifactWriteLimits.withinLinkerLimits(): ArtifactWriteLimits {
    val defaults = ArtifactWriteLimits()
    return copy(
        artifactBytes = minOf(artifactBytes, defaults.artifactBytes),
        sections = minOf(sections, defaults.sections),
        recordsPerSection = minOf(recordsPerSection, defaults.recordsPerSection),
        metadataUtf8Bytes = minOf(metadataUtf8Bytes, defaults.metadataUtf8Bytes),
        utf16CodeUnits = minOf(utf16CodeUnits, defaults.utf16CodeUnits),
        codeBytes = minOf(codeBytes, defaults.codeBytes),
        modules = minOf(modules, defaults.modules),
        functions = minOf(functions, defaults.functions),
        registersPerFunction = minOf(registersPerFunction, defaults.registersPerFunction),
        physicalComponentsPerValue = minOf(physicalComponentsPerValue, defaults.physicalComponentsPerValue),
        safepointsPerFunction = minOf(safepointsPerFunction, defaults.safepointsPerFunction),
        rootsPerSafepoint = minOf(rootsPerSafepoint, defaults.rootsPerSafepoint),
        blocks = minOf(blocks, defaults.blocks),
        imports = minOf(imports, defaults.imports),
        exceptions = minOf(exceptions, defaults.exceptions),
        capabilities = minOf(capabilities, defaults.capabilities),
        debugBytes = minOf(debugBytes, defaults.debugBytes),
    )
}
