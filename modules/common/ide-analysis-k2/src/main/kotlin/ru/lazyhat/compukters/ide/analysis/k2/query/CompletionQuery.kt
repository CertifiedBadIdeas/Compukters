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
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaIdeApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.components.KaExtensionApplicabilityResult
import org.jetbrains.kotlin.analysis.api.components.asSignature
import org.jetbrains.kotlin.analysis.api.components.canBeCalledAsExtensionOn
import org.jetbrains.kotlin.analysis.api.components.createExtensionCandidateChecker
import org.jetbrains.kotlin.analysis.api.components.createUseSiteVisibilityChecker
import org.jetbrains.kotlin.analysis.api.components.defaultType
import org.jetbrains.kotlin.analysis.api.components.expressionType
import org.jetbrains.kotlin.analysis.api.components.fullyExpandedType
import org.jetbrains.kotlin.analysis.api.components.render
import org.jetbrains.kotlin.analysis.api.components.resolveSymbol
import org.jetbrains.kotlin.analysis.api.components.scopeContext
import org.jetbrains.kotlin.analysis.api.components.staticMemberScope
import org.jetbrains.kotlin.analysis.api.components.withNullability
import org.jetbrains.kotlin.analysis.api.renderer.declarations.impl.KaDeclarationRendererForSource
import org.jetbrains.kotlin.analysis.api.renderer.types.KaExpandedTypeRenderingMode
import org.jetbrains.kotlin.analysis.api.renderer.types.impl.KaTypeRendererForSource
import org.jetbrains.kotlin.analysis.api.renderer.types.renderers.KaFunctionalTypeRenderer
import org.jetbrains.kotlin.analysis.api.scopes.KaScope
import org.jetbrains.kotlin.analysis.api.signatures.KaCallableSignature
import org.jetbrains.kotlin.analysis.api.signatures.KaFunctionSignature
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaLocalVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.findClass
import org.jetbrains.kotlin.analysis.api.symbols.findTopLevelCallables
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaNamedSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeNullability
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.render
import org.jetbrains.kotlin.psi.KtBlockStringTemplateEntry
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtSimpleNameStringTemplateEntry
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.types.Variance
import ru.lazyhat.compukters.ide.analysis.AnalysisQuery
import ru.lazyhat.compukters.ide.analysis.AnalysisResult
import ru.lazyhat.compukters.ide.analysis.AnalysisResultLimits
import ru.lazyhat.compukters.ide.analysis.CompletionCallShape
import ru.lazyhat.compukters.ide.analysis.CompletionCallablePresentation
import ru.lazyhat.compukters.ide.analysis.CompletionItem
import ru.lazyhat.compukters.ide.analysis.CompletionKind
import ru.lazyhat.compukters.ide.analysis.CompletionNameMatcher
import ru.lazyhat.compukters.ide.analysis.CompletionSymbol
import ru.lazyhat.compukters.ide.analysis.CompletionTrigger
import ru.lazyhat.compukters.ide.analysis.DeclarationOrigin
import ru.lazyhat.compukters.ide.analysis.k2.standalone.AdmittedK2Snapshot
import ru.lazyhat.compukters.ide.analysis.protocol.AnalysisLimits
import ru.lazyhat.compukters.ide.editor.EditorRange

internal object CompletionQuery {
    @OptIn(KaExperimentalApi::class)
    private val lambdaLabelTypeRenderer =
        KaTypeRendererForSource.WITH_SHORT_NAMES.with {
            expandedTypeRenderingMode = KaExpandedTypeRenderingMode.RENDER_EXPANDED_TYPE
            functionalTypeRenderer = KaFunctionalTypeRenderer.AS_FUNCTIONAL_TYPE
        }

    @OptIn(KaExperimentalApi::class)
    fun execute(
        query: AnalysisQuery.Completion,
        snapshot: AdmittedK2Snapshot,
        limits: AnalysisLimits,
    ): AnalysisResult.Completion {
        val file = requireNotNull(snapshot.files[query.path]) { "analysis source path is not active" }
        val source = file.text
        val sourceLength = snapshot.sourceLengthsUtf16.getValue(query.path)
        val coordinates = snapshot.coordinates(query.path)
        require(query.offsetUtf16 <= sourceLength) { "analysis cursor exceeds source" }
        val context = CompletionContext.parse(file, source, coordinates.toPsi(query.offsetUtf16))
        val items =
            if (!context.allowsCompletion || context.isVariableDeclarationName ||
                (query.trigger == CompletionTrigger.Automatic && context.isFunctionDeclarationName)
            ) {
                emptyList()
            } else {
                analyze(file) { collect(context, file, snapshot, limits, coordinates) }
            }
        return AnalysisResult.Completion.create(
            query.identity,
            coordinates.toSource(context.replacement),
            items,
            sourceLength,
            AnalysisResultLimits(maxCompletionItems = limits.completionItems, maxDetailUtf8Bytes = limits.detailTextBytes),
        )
    }

    @OptIn(KaExperimentalApi::class, KaIdeApi::class)
    private fun KaSession.collect(
        context: CompletionContext,
        file: org.jetbrains.kotlin.psi.KtFile,
        snapshot: AdmittedK2Snapshot,
        limits: AnalysisLimits,
        coordinates: KotlinSourceCoordinates,
    ): List<CompletionItem> {
        if (limits.completionItems == 0) return emptyList()
        val visibility = createUseSiteVisibilityChecker(file.symbol, context.receiver, context.position)
        val rankedComparator = Comparator<RankedCompletion> { left, right -> completionRankComparator.compare(left.rank, right.rank) }
        val ranked = BoundedUniqueBest(limits.completionItems, rankedComparator, RankedCompletion::identity)
        val scopedFqNames = mutableSetOf<String>()
        val matcher = CompletionNameMatcher(context.prefix)
        val nameMatches: (org.jetbrains.kotlin.name.Name) -> Boolean = { name ->
            !name.isSpecial && matcher.quality(name.asString()) > 0
        }
        val scopeContext = file.scopeContext(context.position)
        val receiverType =
            context.receiver?.expressionType?.let { type ->
                if (context.receiver.parent is KtSafeQualifiedExpression) type.withNullability(false) else type
            }
        // An unresolved name has no member scope. Its error type would match unrelated extensions.
        if (context.receiver != null && (receiverType == null || receiverType is KaErrorType)) return emptyList()
        val explicitReceiver =
            context.receiver?.let {
                ExplicitReceiverCompletion(file, context.position, it.text, it.parent is KtSafeQualifiedExpression)
            }
        val nameExpression =
            generateSequence(context.position as com.intellij.psi.PsiElement?) { it.parent }
                .filterIsInstance<KtSimpleNameExpression>()
                .firstOrNull()
        val extensionChecker =
            nameExpression?.takeIf { explicitReceiver == null }?.let { createExtensionCandidateChecker(file, it, context.receiver) }

        fun functionSignature(function: KaFunctionSymbol): KaFunctionSignature<*> {
            val signature = function.asSignature()
            if (!function.isExtension) return signature
            val substitutor =
                if (explicitReceiver != null) {
                    explicitReceiver.substitutor(function)
                } else {
                    (extensionChecker?.computeApplicability(function) as? KaExtensionApplicabilityResult.Applicable)?.substitutor
                } ?: return signature
            return signature.substitute(substitutor)
        }

        val expectedTypes = ExpectedTypeCompletion.run { types(context, file) }

        fun typeQuality(type: KaType?): Int =
            ExpectedTypeCompletion.run {
                quality(
                    if (context.receiver?.parent is KtSafeQualifiedExpression) type?.withNullability(true) else type,
                    expectedTypes,
                )
            }

        fun expressionRank(
            name: String,
            type: KaType?,
            locality: Int,
            detail: String,
        ): CompletionRank {
            val quality = typeQuality(type)
            return CompletionRank(
                applicability = if (quality > 0) 2 else 1,
                prefixQuality = matcher.quality(name),
                locality = locality,
                nameUtf8 = name.encodeToByteArray(),
                signatureUtf8 = detail.encodeToByteArray(),
                expectedTypeQuality = quality,
            )
        }
        val allowsValueItems = context.receiver == null && context.allowsCall()
        if (allowsValueItems) {
            ExpectedTypeCompletion.run { enumEntries(expectedTypes) }.forEach { entry ->
                val id = entry.callableId ?: return@forEach
                val classId = id.classId ?: return@forEach
                val name = entry.name.asString()
                val qualifier = classId.shortClassName.render() + "."
                val label = qualifier + entry.name.render()
                val entryMatch = matcher.quality(name)
                val labelMatch = matcher.quality(label)
                if (entryMatch == 0 && labelMatch == 0) return@forEach
                val text = classId.asSingleFqName().pathSegments().joinToString(".") { it.render() } + "." + entry.name.render()
                val ranges =
                    if (entryMatch >= labelMatch) {
                        matcher.ranges(name).map {
                            EditorRange(
                                it.startUtf16 + qualifier.length + if (entry.name.render().startsWith('`')) 1 else 0,
                                it.endUtf16 + qualifier.length + if (entry.name.render().startsWith('`')) 1 else 0,
                            )
                        }
                    } else {
                        matcher.ranges(label)
                    }
                val origin =
                    when (val mapped = DeclarationOriginMapper.run { map(entry, snapshot) }) {
                        is MappedDeclaration.Location -> mapped.value.origin
                        is MappedDeclaration.PlatformTarget -> DeclarationOrigin.Platform(mapped.identity)
                        null -> null
                    }
                val item =
                    CompletionItem(
                        label,
                        text,
                        CompletionKind.EnumEntry,
                        requiredBoundedUtf8(
                            entry.returnType.render(KaTypeRendererForSource.WITH_SHORT_NAMES, Variance.INVARIANT),
                            limits.detailTextBytes,
                            "enum value type",
                        ),
                        origin,
                        CompletionSymbol(id.asSingleFqName().asString(), null),
                        matchedNameRanges = ranges,
                    )
                ranked.offer(
                    RankedCompletion(
                        item,
                        "$id\u0000enum-value",
                        expressionRank(
                            if (entryMatch >= labelMatch) name else label,
                            entry.returnType,
                            Int.MAX_VALUE,
                            text,
                        ),
                    ),
                )
            }
        }

        NamedArgumentCompletion.run { candidates(context, file, limits) }.forEach { candidate ->
            ranked.offer(
                RankedCompletion(
                    candidate.item,
                    "argument\u0000${candidate.item.insertText}\u0000${candidate.item.detail}",
                    CompletionRank(
                        applicability = if (candidate.best) 4 else 3,
                        prefixQuality = matcher.quality(candidate.name),
                        locality = Int.MAX_VALUE,
                        nameUtf8 = candidate.name.encodeToByteArray(),
                        signatureUtf8 =
                            candidate.item.detail
                                .orEmpty()
                                .encodeToByteArray(),
                    ),
                ),
            )
        }

        val literals = if (allowsValueItems) ExpectedTypeCompletion.run { literals(expectedTypes) }.toMap() else emptyMap()
        (KeywordCompletion.candidates(context) + literals.keys.filter { matcher.quality(it) > 0 }).distinct().forEach { keyword ->
            val item = CompletionItem(keyword, keyword, CompletionKind.Keyword, matchedNameRanges = matcher.ranges(keyword))
            ranked.offer(
                RankedCompletion(
                    item,
                    "keyword\u0000$keyword",
                    CompletionRank(
                        applicability = 2,
                        prefixQuality = matcher.quality(keyword),
                        locality = Int.MAX_VALUE,
                        nameUtf8 = keyword.encodeToByteArray(),
                        signatureUtf8 = ByteArray(0),
                        expectedTypeQuality = typeQuality(literals[keyword]),
                    ),
                ),
            )
        }

        fun accept(
            symbol: KaDeclarationSymbol,
            locality: Int,
            resolvedSignature: KaCallableSignature<*>? = null,
        ) {
            if (!visibility.isVisible(symbol)) return
            val named = symbol as? KaNamedSymbol ?: return
            val name = named.name.asString()
            val detail =
                requiredBoundedUtf8(
                    symbol.render(KaDeclarationRendererForSource.WITH_QUALIFIED_NAMES),
                    limits.detailTextBytes,
                    "completion detail",
                )
            val origin =
                when (val mapped = DeclarationOriginMapper.run { map(symbol, snapshot) }) {
                    is MappedDeclaration.Location -> mapped.value.origin
                    is MappedDeclaration.PlatformTarget -> DeclarationOrigin.Platform(mapped.identity)
                    null -> null
                }
            val fqName = symbol.fqName()
            fqName?.let(scopedFqNames::add)
            val signature = (resolvedSignature as? KaFunctionSignature<*>) ?: (symbol as? KaFunctionSymbol)?.let(::functionSignature)
            val item =
                CompletionItem(
                    signature?.let { completionLabel(it, name) } ?: name,
                    name,
                    if (symbol is KaClassSymbol && isPeripheralValuePosition(context.position) &&
                        symbol.hasPeripheralProviderValue()
                    ) {
                        CompletionKind.PeripheralProvider
                    } else {
                        symbol.completionKind()
                    },
                    detail,
                    origin,
                    fqName?.let { CompletionSymbol(it, null) },
                    callShape = if (context.allowsCall()) signature?.let { callShape(it) } else null,
                    callablePresentation = signature?.let { callablePresentation(it) },
                    matchedNameRanges = matcher.ranges(name),
                )
            ranked.offer(
                RankedCompletion(
                    item,
                    fqName?.let { "$it\u0000$detail" } ?: "scope\u0000$name\u0000$detail",
                    expressionRank(
                        name,
                        when {
                            expectedTypes.isEmpty() -> null
                            symbol is KaFunctionSymbol && !context.allowsCall() -> null
                            signature != null -> signature.returnType
                            resolvedSignature != null -> resolvedSignature.returnType
                            symbol is KaCallableSymbol -> symbol.returnType
                            symbol is KaNamedClassSymbol && symbol.classKind == KaClassKind.OBJECT -> symbol.defaultType
                            else -> null
                        },
                        locality,
                        detail,
                    ),
                ),
            )
        }
        if (receiverType == null) {
            scopeContext.scopes.forEachIndexed { scopeIndex, scopeWithKind ->
                val locality = Int.MAX_VALUE - scopeIndex
                scopeWithKind.scope
                    .callables(nameMatches)
                    .filter { callable ->
                        !callable.isExtension ||
                            scopeContext.implicitReceivers.any { receiver ->
                                callable.canBeCalledAsExtensionOn(receiver.type)
                            }
                    }.forEach { accept(it, locality) }
                scopeWithKind.scope.classifiers(nameMatches).forEach { accept(it, locality) }
            }
            val projectCandidates = snapshot.projectCompletionIndex.lookup(context.prefix, limits.completionItems)
            val platformCandidates = snapshot.platformCompletionIndex.lookup(context.prefix, limits.completionItems)
            val exactCandidates = projectCandidates + platformCandidates
            (projectCandidates + platformCandidates).forEach { declaration ->
                if (declaration.fqName in scopedFqNames) return@forEach
                val importPlan =
                    KotlinImportPlanner.plan(
                        file,
                        declaration,
                        exactCandidates.filter { it.shortName == declaration.shortName },
                    )
                val callable =
                    if (declaration.kind == CompletionKind.Property &&
                        expectedTypes.isEmpty()
                    ) {
                        null
                    } else {
                        indexedCallable(declaration, snapshot)
                    }
                val signature = (callable as? KaFunctionSymbol)?.let(::functionSignature)
                val provider =
                    declaration.kind in setOf(CompletionKind.Class, CompletionKind.Object) &&
                        isPeripheralValuePosition(context.position) &&
                        findClass(ClassId.topLevel(FqName(declaration.fqName)))?.hasPeripheralProviderValue() == true
                val item =
                    CompletionItem(
                        signature?.let { completionLabel(it, declaration.shortName) } ?: declaration.shortName,
                        importPlan.insertText,
                        if (provider) CompletionKind.PeripheralProvider else declaration.kind,
                        declaration.signature,
                        declaration.origin,
                        importPlan.symbol,
                        importPlan.additionalEdits.map(coordinates::toSource),
                        if (context.allowsCall()) signature?.let { callShape(it) } else null,
                        signature?.let { callablePresentation(it) },
                        matcher.ranges(declaration.shortName),
                    )
                val locality =
                    when (declaration.origin) {
                        DeclarationOrigin.Project -> 1_000_000
                        is DeclarationOrigin.Platform -> if (declaration.origin.identity in snapshot.moduleIdentities.values) 500_000 else 0
                    }
                ranked.offer(
                    RankedCompletion(
                        item,
                        "${declaration.fqName}\u0000${declaration.signature}",
                        expressionRank(
                            declaration.shortName,
                            when {
                                expectedTypes.isEmpty() -> {
                                    null
                                }

                                callable is KaFunctionSymbol && !context.allowsCall() -> {
                                    null
                                }

                                signature != null -> {
                                    signature.returnType
                                }

                                callable != null -> {
                                    callable.returnType
                                }

                                declaration.kind == CompletionKind.Object -> {
                                    findClass(
                                        ClassId.topLevel(FqName(declaration.fqName)),
                                    )?.defaultType
                                }

                                else -> {
                                    null
                                }
                            },
                            locality,
                            declaration.signature,
                        ),
                    ),
                )
            }
        } else {
            receiverType.scope?.let { memberScope ->
                memberScope.getCallableSignatures(nameMatches).forEach { accept(it.symbol, Int.MAX_VALUE, it) }
                memberScope.getClassifierSymbols(nameMatches).forEach { accept(it, Int.MAX_VALUE) }
            }
            val receiverClass =
                when (val receiver = context.receiver) {
                    is KtNameReferenceExpression -> {
                        receiver.resolveSymbol() as? KaNamedClassSymbol
                    }

                    is KtDotQualifiedExpression -> {
                        (receiver.selectorExpression as? KtNameReferenceExpression)?.resolveSymbol() as? KaNamedClassSymbol
                    }

                    else -> {
                        null
                    }
                }
            val staticScope: KaScope? = receiverClass?.staticMemberScope
            staticScope?.let {
                it.callables(nameMatches).forEach { symbol -> accept(symbol, Int.MAX_VALUE) }
                it.classifiers(nameMatches).forEach { symbol -> accept(symbol, Int.MAX_VALUE) }
            }
            scopeContext.scopes.forEachIndexed { scopeIndex, scopeWithKind ->
                scopeWithKind.scope
                    .callables(nameMatches)
                    .filter { it.isExtension && it.canBeCalledAsExtensionOn(receiverType) }
                    .forEach { accept(it, Int.MAX_VALUE - scopeIndex - 1) }
            }
        }
        return ranked
            .sorted()
            .map { it.item }
    }

    private fun CompletionContext.allowsCall(): Boolean {
        val ancestors = generateSequence(position as com.intellij.psi.PsiElement?) { it.parent }.toList()
        if (ancestors.any { it is KtStringTemplateExpression } && ancestors.none { it is KtBlockStringTemplateEntry }) return false
        return ancestors.none {
            it is KtImportDirective || it is KtPackageDirective || it is KtCallableReferenceExpression ||
                it is KtTypeReference || it is KtSimpleNameStringTemplateEntry || it is PsiComment
        }
    }

    @OptIn(KaExperimentalApi::class)
    private fun KaSession.indexedCallable(
        declaration: GlobalCompletionDeclaration,
        snapshot: AdmittedK2Snapshot,
    ): KaCallableSymbol? {
        if (declaration.kind != CompletionKind.Function && declaration.kind != CompletionKind.ExtensionFunction &&
            declaration.kind != CompletionKind.MemberFunction && declaration.kind != CompletionKind.Property
        ) {
            return null
        }
        if (declaration.origin == DeclarationOrigin.Project) {
            val file = snapshot.files[declaration.sourcePath] ?: return null
            return generateSequence(file.findElementAt(declaration.sourceRange.startUtf16)) { it.parent }
                .filterIsInstance<KtCallableDeclaration>()
                .firstOrNull { it.textRange.startOffset == declaration.sourceRange.startUtf16 }
                ?.symbol as? KaCallableSymbol
        }
        val fqName = FqName(declaration.fqName)
        val candidates =
            findTopLevelCallables(
                fqName.parent(),
                Name.identifier(declaration.shortName),
            ).filter { if (declaration.kind == CompletionKind.Property) it is KaPropertySymbol else it is KaFunctionSymbol }.toList()
        return candidates.singleOrNull()
            ?: candidates.singleOrNull { it is KaFunctionSymbol && canonicalPlatformSignature(it) == declaration.signature }
    }

    @OptIn(KaExperimentalApi::class)
    private fun KaSession.callShape(signature: KaFunctionSignature<*>): CompletionCallShape {
        val parameters = signature.valueParameters
        val last = parameters.lastOrNull()
        val trailingLambda = trailingLambdaType(last?.symbol, last?.returnType) != null
        val ordinary = if (trailingLambda) parameters.dropLast(1) else parameters
        return CompletionCallShape(
            parameters.isNotEmpty(),
            ordinary.any { !it.symbol.hasDefaultValue && !it.symbol.isVararg },
            trailingLambda,
        )
    }

    @OptIn(KaExperimentalApi::class)
    private fun KaSession.trailingLambdaType(
        parameter: KaValueParameterSymbol?,
        parameterType: KaType?,
    ): KaFunctionType? {
        if (parameter == null || parameter.isVararg) return null
        val type = parameterType?.fullyExpandedType as? KaFunctionType ?: return null
        return type.takeIf { it.nullability == KaTypeNullability.NON_NULLABLE }
    }

    @OptIn(KaExperimentalApi::class)
    private fun KaSession.completionLabel(
        signature: KaFunctionSignature<*>,
        name: String,
    ): String {
        val single = signature.valueParameters.singleOrNull()
        val lambdaType = trailingLambdaType(single?.symbol, single?.returnType)
        return if (lambdaType != null) {
            buildString {
                append(name)
                append(" { ")
                append(requireNotNull(single).name.asString())
                append(": ")
                append(lambdaType.render(lambdaLabelTypeRenderer, Variance.INVARIANT))
                if (single.symbol.hasDefaultValue) append(" = …")
                append(" }")
            }
        } else {
            signature.valueParameters.joinToString(prefix = "$name(", postfix = ")") { parameter ->
                buildString {
                    if (parameter.symbol.isVararg) append("vararg ")
                    append(parameter.name.asString())
                    append(": ")
                    append(parameter.returnType.render(KaTypeRendererForSource.WITH_SHORT_NAMES, Variance.INVARIANT))
                    if (parameter.symbol.hasDefaultValue) append(" = …")
                }
            }
        }
    }

    @OptIn(KaExperimentalApi::class)
    private fun KaSession.callablePresentation(signature: KaFunctionSignature<*>): CompletionCallablePresentation =
        CompletionCallablePresentation(
            signature.symbol.receiverParameter
                ?.returnType
                ?.render(KaTypeRendererForSource.WITH_SHORT_NAMES, Variance.INVARIANT),
            signature.symbol.callableId
                ?.packageName
                ?.asString()
                ?.takeIf { it.isNotEmpty() },
            signature.returnType.render(KaTypeRendererForSource.WITH_SHORT_NAMES, Variance.INVARIANT),
        )
}

private data class RankedCompletion(
    val item: CompletionItem,
    val identity: String,
    val rank: CompletionRank,
)

private fun KaDeclarationSymbol.fqName(): String? =
    when (this) {
        is KaCallableSymbol -> callableId?.asSingleFqName()?.asString()
        is KaClassLikeSymbol -> classId?.asSingleFqName()?.asString()
        else -> null
    }

private fun org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol.completionKind(): CompletionKind =
    when (this) {
        is KaValueParameterSymbol -> {
            CompletionKind.Parameter
        }

        is KaLocalVariableSymbol -> {
            CompletionKind.LocalVariable
        }

        is KaFunctionSymbol -> {
            when {
                isExtension -> CompletionKind.ExtensionFunction
                callableId?.classId != null -> CompletionKind.MemberFunction
                else -> CompletionKind.Function
            }
        }

        is KaPropertySymbol -> {
            CompletionKind.Property
        }

        is KaTypeParameterSymbol -> {
            CompletionKind.TypeParameter
        }

        is KaNamedClassSymbol -> {
            when (classKind) {
                KaClassKind.INTERFACE -> CompletionKind.Interface

                KaClassKind.OBJECT,
                KaClassKind.COMPANION_OBJECT,
                KaClassKind.ANONYMOUS_OBJECT,
                -> CompletionKind.Object

                else -> CompletionKind.Class
            }
        }

        else -> {
            CompletionKind.Property
        }
    }
