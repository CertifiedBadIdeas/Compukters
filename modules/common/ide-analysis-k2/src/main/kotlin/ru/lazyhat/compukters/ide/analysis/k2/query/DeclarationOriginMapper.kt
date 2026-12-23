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

package ru.lazyhat.compukters.ide.analysis.k2.query

import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.containingSymbol
import org.jetbrains.kotlin.analysis.api.components.render
import org.jetbrains.kotlin.analysis.api.renderer.declarations.impl.KaDeclarationRendererForSource
import org.jetbrains.kotlin.analysis.api.renderer.types.impl.KaTypeRendererForSource
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.findClass
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.types.Variance
import ru.lazyhat.compukters.ide.analysis.DeclarationLocation
import ru.lazyhat.compukters.ide.analysis.DeclarationOrigin
import ru.lazyhat.compukters.ide.analysis.k2.standalone.AdmittedK2Snapshot
import ru.lazyhat.compukters.ide.editor.EditorRange

internal object DeclarationOriginMapper {
    fun MappedDeclaration.origin(): DeclarationOrigin =
        when (this) {
            is MappedDeclaration.Location -> value.origin
            is MappedDeclaration.PlatformTarget -> DeclarationOrigin.Platform(identity)
        }

    @OptIn(KaExperimentalApi::class)
    fun KaSession.map(
        symbol: KaSymbol,
        snapshot: AdmittedK2Snapshot,
    ): MappedDeclaration? {
        val navigableSymbol = (symbol as? KaConstructorSymbol)?.containingClassId?.let(::findClass) ?: symbol
        val declaration =
            if (navigableSymbol.origin == KaSymbolOrigin.SOURCE) {
                navigableSymbol.psi as? KtNamedDeclaration
            } else {
                null
            }
        val name = declaration?.nameIdentifier
        val path =
            snapshot.files.entries
                .firstOrNull { (_, file) -> file == declaration?.containingKtFile }
                ?.key
        if (path != null && name != null) {
            return MappedDeclaration.Location(
                DeclarationLocation.Source(
                    DeclarationOrigin.Project,
                    path,
                    EditorRange(name.textRange.startOffset, name.textRange.endOffset),
                ),
            )
        }
        if (navigableSymbol is KaValueParameterSymbol) {
            val owner = navigableSymbol.containingSymbol as? KaFunctionSymbol ?: return null
            val mapped = map(owner, snapshot)
            if (mapped !is MappedDeclaration.PlatformTarget) return mapped
            val function = mapped.declaration(snapshot) as? KtFunction ?: return null
            val parameter = function.valueParameters.singleOrNull { it.name == navigableSymbol.name.asString() } ?: return null
            return mapped.copy(startUtf16 = parameter.textRange.startOffset, endUtf16 = parameter.textRange.endOffset)
        }
        val stableId = navigableSymbol.stableId()?.replace('/', '.') ?: return null
        val targetSignature =
            (navigableSymbol as? KaDeclarationSymbol)?.render(KaDeclarationRendererForSource.WITH_QUALIFIED_NAMES)
        val canonicalSignature = (navigableSymbol as? KaFunctionSymbol)?.let(::canonicalPlatformSignature)
        val candidates = snapshot.platform.declarations.filter { it.symbol == stableId }
        // The runtime metadata keeps value-class storage in its owner, without separate field entries.
        if (candidates.isEmpty() && navigableSymbol is KaPropertySymbol) {
            val owner = navigableSymbol.callableId?.classId?.let(::findClass) ?: return null
            return when (val mapped = map(owner, snapshot)) {
                is MappedDeclaration.PlatformTarget -> {
                    val klass = mapped.declaration(snapshot) as? KtClass ?: return null
                    val parameter =
                        klass.primaryConstructorParameters.singleOrNull {
                            it.hasValOrVar() && it.name == navigableSymbol.name.asString()
                        } ?: return null
                    mapped.copy(startUtf16 = parameter.textRange.startOffset, endUtf16 = parameter.textRange.endOffset)
                }

                is MappedDeclaration.Location -> {
                    mapped.takeIf { it.value is DeclarationLocation.SourceUnavailable }
                }

                null -> {
                    null
                }
            }
        }
        val platformDeclaration =
            candidates.singleOrNull()
                ?: candidates.singleOrNull { declaration -> declaration.signature == canonicalSignature }
                ?: candidates.firstOrNull { declaration -> declaration.signature == targetSignature }
                ?: return null
        val identity = snapshot.moduleIdentities[platformDeclaration.module] ?: return null
        val sourcePath =
            snapshot.platformSourceFiles.keys.singleOrNull { path ->
                path.value == platformDeclaration.sourcePath || path.value.endsWith("/${platformDeclaration.sourcePath}")
            }
        return if (sourcePath != null) {
            MappedDeclaration.PlatformTarget(
                identity,
                sourcePath,
                platformDeclaration.startUtf16,
                platformDeclaration.endUtf16,
            )
        } else {
            MappedDeclaration.Location(DeclarationLocation.SourceUnavailable(DeclarationOrigin.Platform(identity)))
        }
    }

    private fun MappedDeclaration.PlatformTarget.declaration(snapshot: AdmittedK2Snapshot): KtNamedDeclaration? {
        val file = snapshot.platformSourceFiles[sourcePath] ?: return null
        if (file.textLength == 0) return null
        return generateSequence(file.findElementAt(startUtf16.coerceAtMost(file.textLength - 1))) { it.parent }
            .filterIsInstance<KtNamedDeclaration>()
            .firstOrNull { it.textRange.startOffset <= startUtf16 && it.textRange.endOffset >= endUtf16 }
    }

    fun resolvePlatformSource(
        target: MappedDeclaration.PlatformTarget,
        snapshot: AdmittedK2Snapshot,
    ): DeclarationLocation {
        val declaration =
            target.declaration(snapshot)
                ?: return DeclarationLocation.SourceUnavailable(DeclarationOrigin.Platform(target.identity))
        val identifier =
            declaration.nameIdentifier
                ?: return DeclarationLocation.SourceUnavailable(DeclarationOrigin.Platform(target.identity))
        return DeclarationLocation.Source(
            DeclarationOrigin.Platform(target.identity),
            target.sourcePath,
            EditorRange(identifier.textRange.startOffset, identifier.textRange.endOffset),
        )
    }
}

@OptIn(KaExperimentalApi::class)
internal fun KaSession.canonicalPlatformSignature(symbol: KaFunctionSymbol): String {
    val parameters =
        symbol.valueParameters
            .map { it.returnType }
            .joinToString(",") { type ->
                type.render(KaTypeRendererForSource.WITH_SHORT_NAMES, Variance.INVARIANT).canonicalPlatformTypeText()
            }
    val result = symbol.returnType.render(KaTypeRendererForSource.WITH_SHORT_NAMES, Variance.INVARIANT).canonicalPlatformTypeText()
    val receiver =
        symbol.receiverParameter
            ?.returnType
            ?.render(KaTypeRendererForSource.WITH_SHORT_NAMES, Variance.INVARIANT)
            ?.canonicalPlatformTypeText()
            ?.let { "$it." }
            .orEmpty()
    return "fun($receiver$parameters):$result"
}

// PlatformMetadataCompiler indexes source type syntax without whitespace or use-site variance.
// Normalize nested generics and callback syntax the same way without changing displayed signatures.
private fun String.canonicalPlatformTypeText(): String = replace(Regex("\\b(out|in)\\s+"), "").replace(Regex("\\s+"), "")

private fun KaSymbol.stableId(): String? =
    when (this) {
        is KaCallableSymbol -> callableId?.toString()
        is KaClassLikeSymbol -> classId?.asString()
        else -> null
    }

internal sealed interface MappedDeclaration {
    data class Location(
        val value: DeclarationLocation,
    ) : MappedDeclaration

    data class PlatformTarget(
        val identity: ru.lazyhat.compukters.ide.analysis.AnalysisModuleIdentity,
        val sourcePath: ru.lazyhat.compukters.compiler.worker.protocol.VirtualSourcePath,
        val startUtf16: Int,
        val endUtf16: Int,
    ) : MappedDeclaration
}
