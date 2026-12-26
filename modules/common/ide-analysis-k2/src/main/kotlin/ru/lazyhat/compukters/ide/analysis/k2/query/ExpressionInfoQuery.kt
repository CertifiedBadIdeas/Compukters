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

import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.base.KaConstantValue
import org.jetbrains.kotlin.analysis.api.components.declaredMemberScope
import org.jetbrains.kotlin.analysis.api.components.evaluate
import org.jetbrains.kotlin.analysis.api.components.expandedSymbol
import org.jetbrains.kotlin.analysis.api.components.expressionType
import org.jetbrains.kotlin.analysis.api.components.render
import org.jetbrains.kotlin.analysis.api.components.resolveSymbol
import org.jetbrains.kotlin.analysis.api.components.resolveToSymbols
import org.jetbrains.kotlin.analysis.api.renderer.declarations.KaCallableReturnTypeFilter
import org.jetbrains.kotlin.analysis.api.renderer.declarations.impl.KaDeclarationRendererForSource
import org.jetbrains.kotlin.analysis.api.renderer.types.impl.KaTypeRendererForSource
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.types.Variance
import ru.lazyhat.compukters.ide.analysis.AnalysisQuery
import ru.lazyhat.compukters.ide.analysis.AnalysisResult
import ru.lazyhat.compukters.ide.analysis.AnalysisResultLimits
import ru.lazyhat.compukters.ide.analysis.DeclarationLocation
import ru.lazyhat.compukters.ide.analysis.DeclarationOrigin
import ru.lazyhat.compukters.ide.analysis.EditorExpressionInfo
import ru.lazyhat.compukters.ide.analysis.HoverTypeLink
import ru.lazyhat.compukters.ide.analysis.k2.standalone.AdmittedK2Snapshot
import ru.lazyhat.compukters.ide.analysis.protocol.AnalysisLimits
import ru.lazyhat.compukters.ide.editor.EditorRange

internal object ExpressionInfoQuery {
    private val resourcePattern = Regex("#?[a-z0-9_.-]+:[a-z0-9_./-]+")

    // Use the resolved declaration, never an arbitrary literal on the same line.
    @OptIn(KaExperimentalApi::class)
    private fun KaSession.resourceId(
        declaration: PsiElement?,
        limit: Int,
    ): String? {
        val property = declaration as? KtProperty ?: return null
        if (property.isVar || property.getter != null) return null
        val initializer = property.initializer ?: return null
        if (property.hasModifier(KtTokens.CONST_KEYWORD)) {
            val value = (initializer.evaluate() as? KaConstantValue.StringValue)?.value ?: return null
            return value.takeIf { it.length <= limit && resourcePattern.matches(it) }
        }
        return (initializer as? KtStringTemplateExpression)?.literalResourceId(limit)
    }

    private fun KtStringTemplateExpression.literalResourceId(limit: Int): String? {
        val entry = entries.singleOrNull() as? KtLiteralStringTemplateEntry ?: return null
        if (entry.textLength > limit) return null
        return entry.text.takeIf(resourcePattern::matches)
    }

    @OptIn(KaExperimentalApi::class)
    private val hoverDeclarationRenderer =
        KaDeclarationRendererForSource.WITH_SHORT_NAMES.with {
            returnTypeFilter = KaCallableReturnTypeFilter.ALWAYS
        }

    @OptIn(KaExperimentalApi::class)
    private fun KaSession.typeLinks(
        symbol: KaDeclarationSymbol?,
        signature: String?,
        snapshot: AdmittedK2Snapshot,
        limit: Int,
    ): List<HoverTypeLink> {
        if (symbol == null || signature == null || ':' !in signature) return emptyList()
        val links = mutableListOf<HoverTypeLink>()
        val pending = ArrayDeque<Pair<KaDeclarationSymbol, Int>>()
        pending.addLast(symbol to -1)
        var remaining = limit
        while (pending.isNotEmpty() && links.size < HoverTypeLink.MAX_LINKS) {
            val (owner, index) = pending.removeFirst()
            val text = if (index == -1) signature else links[index].signature
            if (':' !in text) continue

            fun link(
                callable: KaCallableSymbol,
                offset: Int,
            ) {
                if (offset < 2 || links.size >= HoverTypeLink.MAX_LINKS) return
                val type = callable.returnType.expandedSymbol ?: return
                val name = type.name?.asString() ?: return
                if (!text.startsWith(name, offset) || text.getOrNull(offset + name.length)?.isJavaIdentifierPart() == true) return
                val mapped = DeclarationOriginMapper.run { map(type, snapshot) } ?: return
                val location =
                    when (mapped) {
                        is MappedDeclaration.Location -> snapshot.editorLocation(mapped.value)
                        is MappedDeclaration.PlatformTarget -> DeclarationOriginMapper.resolvePlatformSource(mapped, snapshot)
                    } as? DeclarationLocation.Source ?: return
                val rendered = type.render(hoverDeclarationRenderer)
                val docs = SymbolDocumentation.run { documentation(type, snapshot, limit) }
                val bytes = rendered.toByteArray().size + (docs?.toByteArray()?.size ?: 0) + name.toByteArray().size
                if (bytes > remaining) return
                remaining -= bytes
                if (links.none { it.location == location }) pending.addLast(type to links.size)
                links += HoverTypeLink(name, rendered, docs, location, offset, index)
            }

            if (owner is KaCallableSymbol) link(owner, text.lastIndexOf(": ") + 2)
            val function =
                when (owner) {
                    is KaFunctionSymbol -> owner
                    is KaClassSymbol -> owner.declaredMemberScope.constructors.firstOrNull { it.isPrimary }
                    else -> null
                }
            for (parameter in function?.valueParameters.orEmpty()) {
                val marker = parameter.name.asString() + ": "
                val start = text.indexOf(marker)
                if (start >= 0 && text.getOrNull(start - 1)?.isJavaIdentifierPart() != true) link(parameter, start + marker.length)
            }
        }
        return links
    }

    @OptIn(KaExperimentalApi::class)
    fun execute(
        query: AnalysisQuery.ExpressionInfo,
        snapshot: AdmittedK2Snapshot,
        limits: AnalysisLimits,
    ): AnalysisResult.ExpressionInfo {
        val file = requireNotNull(snapshot.files[query.path]) { "analysis source path is not active" }
        val sourceLength = snapshot.sourceLengthsUtf16.getValue(query.path)
        require(query.offsetUtf16 <= sourceLength) { "analysis cursor exceeds source" }
        val coordinates = snapshot.coordinates(query.path)
        val cursor = coordinates.toPsi(query.offsetUtf16)
        // Kotlin may attach a leading comment to a named function, which itself has a type.
        val element =
            file.findElementAt(cursor)?.takeUnless { leaf ->
                leaf is PsiWhiteSpace || leaf.node.elementType == KtTokens.FUN_KEYWORD ||
                    generateSequence(leaf) { it.parent }.any { it is PsiComment }
            }
        val expressions =
            generateSequence(element) { it.parent }
                .filterIsInstance<KtExpression>()
                .filter { it.textRange.length > 0 }
                .toList()
        val declaration =
            generateSequence(element) { it.parent }
                .filterIsInstance<KtNamedDeclaration>()
                .firstOrNull { candidate ->
                    val range = candidate.nameIdentifier?.textRange
                    range != null && cursor in range.startOffset until range.endOffset
                }
        val info =
            element?.let {
                analyze(file) {
                    // A type reference has no expression type. Walking past it would pick
                    // the enclosing function's return type, often Unit.
                    val typeName = (element.parent as? KtNameReferenceExpression)?.takeIf { it.parent is KtUserType }
                    if (declaration != null || typeName != null) {
                        val declarationSymbol =
                            declaration?.symbol
                                ?: typeName?.mainReference?.resolveToSymbols()?.singleOrNull() as? KaDeclarationSymbol
                                ?: return@analyze null
                        val nameRange = requireNotNull(declaration?.nameIdentifier ?: typeName).textRange
                        val signature =
                            requiredBoundedUtf8(
                                declarationSymbol.render(hoverDeclarationRenderer),
                                limits.detailTextBytes,
                                "callable signature",
                            )
                        return@analyze EditorExpressionInfo(
                            query.path,
                            coordinates.toSource(EditorRange(nameRange.startOffset, nameRange.endOffset)),
                            requiredBoundedUtf8(
                                (declarationSymbol as? KaCallableSymbol)?.returnType?.render(
                                    KaTypeRendererForSource.WITH_SHORT_NAMES,
                                    Variance.INVARIANT,
                                )
                                    ?: requireNotNull(declaration?.name ?: typeName?.getReferencedName()),
                                limits.detailTextBytes,
                                "rendered type",
                            ),
                            signature = signature,
                            origin =
                                DeclarationOriginMapper
                                    .run { map(declarationSymbol, snapshot) }
                                    ?.let { mapped -> DeclarationOriginMapper.run { mapped.origin() } },
                            resourceId = resourceId(declaration, limits.detailTextBytes),
                            typeLinks = typeLinks(declarationSymbol, signature, snapshot, limits.detailTextBytes),
                            documentation = SymbolDocumentation.run { documentation(declarationSymbol, snapshot, limits.detailTextBytes) },
                        )
                    }
                    val expression = expressions.firstOrNull { candidate -> candidate.expressionType != null } ?: return@analyze null
                    val rendered =
                        requiredBoundedUtf8(
                            requireNotNull(expression.expressionType).render(KaTypeRendererForSource.WITH_SHORT_NAMES, Variance.INVARIANT),
                            limits.detailTextBytes,
                            "rendered type",
                        )
                    val reference = expressions.filterIsInstance<KtNameReferenceExpression>().firstOrNull()
                    // Internal calls in a library file can be invisible from the isolated analysis
                    // module. Use navigation's candidate only for an exact attachment and an unambiguous call.
                    val symbol =
                        reference?.resolveSymbol()
                            ?: if (reference != null && snapshot.platformSourceFiles[query.path]?.textMatches(file) == true) {
                                resolveCursorSymbols(file, cursor).singleOrNull() as? KaDeclarationSymbol
                            } else {
                                null
                            }
                    val signature =
                        symbol
                            ?.render(hoverDeclarationRenderer)
                            ?.let { value -> requiredBoundedUtf8(value, limits.detailTextBytes, "callable signature") }
                    val origin =
                        symbol
                            ?.let { resolved -> DeclarationOriginMapper.run { map(resolved, snapshot) } }
                            ?.let { mapped -> DeclarationOriginMapper.run { mapped.origin() } }
                    EditorExpressionInfo(
                        query.path,
                        coordinates.toSource(EditorRange(expression.textRange.startOffset, expression.textRange.endOffset)),
                        rendered,
                        signature = signature,
                        typeLinks = typeLinks(symbol, signature, snapshot, limits.detailTextBytes),
                        origin = origin,
                        resourceId =
                            if (expression is KtStringTemplateExpression) {
                                expression.literalResourceId(limits.detailTextBytes)
                            } else {
                                resourceId(symbol?.psi, limits.detailTextBytes)
                            },
                        documentation = symbol?.let { SymbolDocumentation.run { documentation(it, snapshot, limits.detailTextBytes) } },
                    )
                }
            }
        return AnalysisResult.ExpressionInfo.create(
            query.identity,
            info,
            snapshot.sourceLengthsUtf16,
            AnalysisResultLimits(maxDetailUtf8Bytes = limits.detailTextBytes),
            platformSourceLengthsUtf16 =
                info
                    ?.typeLinks
                    .orEmpty()
                    .mapNotNull { (it.location.origin as? DeclarationOrigin.Platform)?.identity }
                    .distinct()
                    .associateWith { snapshot.platformSourceFiles.mapValues { it.value.textLength } },
        )
    }
}
