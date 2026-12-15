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

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrFileEntry
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import ru.lazyhat.compukters.compiler.k2.engine.intrinsic.PlatformCapabilityId
import ru.lazyhat.compukters.compiler.worker.protocol.BinaryValue
import ru.lazyhat.compukters.compiler.worker.protocol.VirtualSourcePath
import ru.lazyhat.compukters.compiler.worker.protocol.WorkerDiagnostic
import ru.lazyhat.compukters.compiler.worker.protocol.WorkerLimits
import ru.lazyhat.compukters.platform.bundle.PlatformDeclaration
import ru.lazyhat.compukters.platform.bundle.PlatformDeclarationIdentity
import ru.lazyhat.compukters.platform.bundle.PlatformDefaultArgument
import ru.lazyhat.compukters.platform.bundle.PlatformModuleId
import ru.lazyhat.compukters.platform.bundle.PlatformScalarConstant
import ru.lazyhat.compukters.platform.bundle.PlatformScalarType
import java.nio.file.Path
import java.util.IdentityHashMap
import ru.lazyhat.compukters.compiler.k2.engine.intrinsic.TrustedIntrinsicRegistry as CanonicalIntrinsicRegistry

fun interface CompilationIrSink {
    fun accept(
        module: IrModuleFragment,
        pluginContext: IrPluginContext,
    )
}

class CompilationSession(
    val irSink: CompilationIrSink,
    val artifactSink: (BinaryValue) -> Unit = {},
    val diagnosticSink: (WorkerDiagnostic) -> Unit = {},
    sourcePaths: Map<String, VirtualSourcePath> = emptyMap(),
    trustedPlatformSourceModules: Map<String, PlatformModuleId> = emptyMap(),
    val canonicalIntrinsicRegistry: CanonicalIntrinsicRegistry? = null,
    val capabilityShapes: Map<PlatformCapabilityId, PlatformCapabilityShape> = emptyMap(),
    val selectedPlatformModules: Set<PlatformModuleId> = emptySet(),
    platformFunctions: List<PlatformFunctionLink> = emptyList(),
    val platformDefaults: Map<PlatformDeclarationIdentity, List<PlatformDefaultArgument?>> = emptyMap(),
    val platformTypes: List<PlatformTypeLink> = emptyList(),
    val platformFields: List<PlatformFieldLink> = emptyList(),
    val platformScalarTypes: List<PlatformScalarType> = emptyList(),
    val platformScalarConstants: List<PlatformScalarConstant> = emptyList(),
    val sourcePlatformPaths: Set<VirtualSourcePath> = emptySet(),
    val sourcePlatformDeclarations: List<PlatformDeclaration> = emptyList(),
    val limits: WorkerLimits = WorkerLimits(),
) {
    val sourcePlatformSymbols: Set<String> = sourcePlatformDeclarations.mapTo(linkedSetOf(), PlatformDeclaration::symbol)
    val platformFunctions: List<PlatformFunctionLink> = platformFunctions.toList()
    private val platformFunctionsBySymbol = this.platformFunctions.groupBy(PlatformFunctionLink::symbol)

    internal fun platformFunctionsFor(symbol: String?): List<PlatformFunctionLink> = platformFunctionsBySymbol[symbol].orEmpty()

    internal var expansionBudget = GuestIrOptimizations.ExpansionBudget(0)
    internal val localVersions = GuestLocalVersions()
    internal val stableListParameters = mutableMapOf<IrSimpleFunctionSymbol, Int>()
    internal val normalizedGuestModules = java.util.Collections.newSetFromMap(IdentityHashMap<IrModuleFragment, Boolean>())
    private val specializationNames = linkedSetOf<String>()
    val materializedPlatformSpecializations: Set<String> get() = specializationNames.toSet()

    internal fun recordPlatformSpecializations(names: Collection<String>) {
        specializationNames += names
    }

    private val originalSourcePaths = IdentityHashMap<IrElement, VirtualSourcePath>()
    private val originalSourceFiles = mutableMapOf<VirtualSourcePath, IrFileEntry>()

    internal fun recordSourceFile(
        path: VirtualSourcePath,
        entry: IrFileEntry,
    ) {
        originalSourceFiles[path] = entry
    }

    internal fun sourcePosition(
        path: VirtualSourcePath,
        offset: Int,
    ): Pair<UInt, UInt>? {
        val entry = originalSourceFiles[path] ?: return null
        if (offset < 0 || offset > entry.maxOffset) return null
        val line = entry.getLineNumber(offset)
        val column = entry.getColumnNumber(offset)
        return if (line >= 0 && column >= 0) (line + 1).toUInt() to (column + 1).toUInt() else null
    }

    internal fun recordSource(
        element: IrElement,
        path: VirtualSourcePath,
    ) {
        originalSourcePaths[element.attributeOwnerId] = path
    }

    internal fun originalSourcePath(element: IrElement?): VirtualSourcePath? = element?.let { originalSourcePaths[it.attributeOwnerId] }

    private val sourcePaths = sourcePaths.mapKeys { (path, _) -> normalize(path) }
    private val trustedPlatformSourceModules = trustedPlatformSourceModules.mapKeys { (path, _) -> normalize(path) }

    fun virtualSourcePath(physicalPath: String?): VirtualSourcePath? = physicalPath?.let { sourcePaths[normalize(it)] }

    fun trustedPlatformModule(physicalPath: String?): PlatformModuleId? = physicalPath?.let { trustedPlatformSourceModules[normalize(it)] }

    private fun normalize(path: String): String =
        runCatching {
            Path
                .of(path)
                .toAbsolutePath()
                .normalize()
                .toString()
        }.getOrDefault(path)
}

data class PlatformCapabilityShape(
    val abiMinor: Int,
    val operationCount: UInt,
) {
    init {
        require(abiMinor in 0..UShort.MAX_VALUE.toInt()) { "capability ABI minor is out of range" }
        require(operationCount > 0u) { "capability operation count must be positive" }
    }
}

data class PlatformFunctionLink(
    val symbol: String,
    val signature: String,
    val exportName: String,
    val moduleHash: ByteArray,
    val defaultArguments: List<PlatformDefaultArgument?> = emptyList(),
) {
    init {
        require(moduleHash.size == 32) { "platform function module hash must be SHA-256" }
    }
}

data class PlatformTypeLink(
    val symbol: String,
    val exportName: String,
    val moduleHash: ByteArray,
) {
    init {
        require(moduleHash.size == 32) { "platform type module hash must be SHA-256" }
    }
}

data class PlatformFieldLink(
    val symbol: String,
    val ownerSymbol: String,
    val exportName: String,
    val static: Boolean,
    val moduleHash: ByteArray,
) {
    init {
        require(moduleHash.size == 32) { "platform field module hash must be SHA-256" }
    }
}

object CompilationBridge {
    private val active = ThreadLocal<CompilationSession?>()

    fun <T> withSession(
        session: CompilationSession,
        action: () -> T,
    ): T {
        check(active.get() == null) { "a compiler session is already active on this thread" }
        active.set(session)
        return try {
            action()
        } finally {
            active.remove()
        }
    }

    internal fun requireSession(): CompilationSession =
        checkNotNull(active.get()) { "K2 IR extension ran without an active compilation session" }
}
