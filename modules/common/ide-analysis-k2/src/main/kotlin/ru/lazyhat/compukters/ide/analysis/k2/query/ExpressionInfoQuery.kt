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
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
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
    private fun KaSession.typeLink(
        symbol: KaDeclarationSymbol?,
        snapshot: AdmittedK2Snapshot,
        limit: Int,
    ): HoverTypeLink? {
        val type = (symbol as? KaCallableSymbol)?.returnType?.expandedSymbol ?: return null
        val name = type.name?.asString() ?: return null
        val mapped = DeclarationOriginMapper.run { map(type, snapshot) } ?: return null
        val location =
            when (mapped) {
                is MappedDeclaration.Location -> mapped.value
                is MappedDeclaration.PlatformTarget -> DeclarationOriginMapper.resolvePlatformSource(mapped, snapshot)
            } as? DeclarationLocation.Source ?: return null
        val signature = type.render(hoverDeclarationRenderer)
        if (signature.toByteArray().size > limit) return null
        return HoverTypeLink(name, signature, SymbolDocumentation.run { documentation(type, snapshot, limit) }, location)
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
        // Kotlin may attach a leading comment to a named function, which itself has a type.
        val element =
            file.findElementAt(query.offsetUtf16)?.takeUnless { leaf ->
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
                    range != null && query.offsetUtf16 in range.startOffset until range.endOffset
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
                        return@analyze EditorExpressionInfo(
                            query.path,
                            EditorRange(nameRange.startOffset, nameRange.endOffset),
                            requiredBoundedUtf8(
                                (declarationSymbol as? KaCallableSymbol)?.returnType?.render(
                                    KaTypeRendererForSource.WITH_SHORT_NAMES,
                                    Variance.INVARIANT,
                                )
                                    ?: requireNotNull(declaration?.name ?: typeName?.getReferencedName()),
                                limits.detailTextBytes,
                                "rendered type",
                            ),
                            signature =
                                declarationSymbol
                                    .render(hoverDeclarationRenderer)
                                    .let { value -> requiredBoundedUtf8(value, limits.detailTextBytes, "callable signature") },
                            origin =
                                DeclarationOriginMapper
                                    .run { map(declarationSymbol, snapshot) }
                                    ?.let { mapped -> DeclarationOriginMapper.run { mapped.origin() } },
                            resourceId = resourceId(declaration, limits.detailTextBytes),
                            returnTypeLink = typeLink(declarationSymbol, snapshot, limits.detailTextBytes),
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
                                resolveCursorSymbols(file, query.offsetUtf16).singleOrNull() as? KaDeclarationSymbol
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
                        EditorRange(expression.textRange.startOffset, expression.textRange.endOffset),
                        rendered,
                        signature = signature,
                        returnTypeLink = typeLink(symbol, snapshot, limits.detailTextBytes),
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
                (info?.returnTypeLink?.location?.origin as? DeclarationOrigin.Platform)
                    ?.let { origin ->
                        mapOf(origin.identity to snapshot.platformSourceFiles.mapValues { it.value.textLength })
                    }.orEmpty(),
        )
    }
}
