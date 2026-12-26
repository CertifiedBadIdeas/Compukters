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

import com.intellij.openapi.application.ReadAction
import org.jetbrains.kotlin.analysis.api.analyze
import ru.lazyhat.compukters.ide.analysis.AnalysisQuery
import ru.lazyhat.compukters.ide.analysis.AnalysisResult
import ru.lazyhat.compukters.ide.analysis.EditorPresentationLimits
import ru.lazyhat.compukters.ide.analysis.SnapshotPresentation
import ru.lazyhat.compukters.ide.analysis.k2.standalone.AdmittedK2Snapshot
import ru.lazyhat.compukters.ide.analysis.protocol.AnalysisLimits

internal object K2QueryDispatcher {
    fun execute(
        query: AnalysisQuery,
        snapshot: AdmittedK2Snapshot,
        limits: AnalysisLimits,
    ): AnalysisResult {
        require(query.identity == snapshot.identity) { "analysis query identity is not active" }
        if (query is AnalysisQuery.ImportFixes) return ImportFixQuery.execute(query, snapshot, limits)
        if (query is AnalysisQuery.Rename) return RenameQuery.execute(query, snapshot, limits)
        return ReadAction.compute<AnalysisResult, RuntimeException> {
            when (query) {
                is AnalysisQuery.Presentation -> presentation(query, snapshot, limits)
                is AnalysisQuery.Completion -> CompletionQuery.execute(query, snapshot, limits)
                is AnalysisQuery.ExpressionInfo -> ExpressionInfoQuery.execute(query, snapshot, limits)
                is AnalysisQuery.ParameterInfo -> ParameterInfoQuery.execute(query, snapshot, limits)
                is AnalysisQuery.Declaration -> DeclarationQuery.execute(query, snapshot, limits)
                is AnalysisQuery.References -> ReferenceQuery.execute(query, snapshot, limits)
                is AnalysisQuery.ImportFixes -> error("import fixes execute outside K2 read actions")
                is AnalysisQuery.Format -> error("format queries execute outside K2 read actions")
                is AnalysisQuery.Rename -> error("rename queries execute outside K2 read actions")
            }
        }
    }

    private fun presentation(
        query: AnalysisQuery.Presentation,
        snapshot: AdmittedK2Snapshot,
        limits: AnalysisLimits,
    ): AnalysisResult.Presentation {
        val file = requireNotNull(snapshot.files[query.path]) { "analysis source path is not active" }
        val collected =
            analyze(file) {
                PresentationParts(
                    if (query.includeDiagnostics) DiagnosticQuery.collect(this, query.path, file, limits) else emptyList(),
                    SemanticTokenQuery.collect(this, query.path, file, limits),
                    MethodUsageQuery.collect(this, query.path, file, snapshot, limits),
                    PeripheralLookupQuery.collect(this, query.path, file, limits, snapshot),
                )
            }
        val coordinates = snapshot.coordinates(query.path)
        val editor =
            if (coordinates == KotlinSourceCoordinates.Identity) {
                collected
            } else {
                PresentationParts(
                    collected.diagnostics.map { it.copy(range = it.range?.let(coordinates::toSource)) },
                    collected.semanticTokens.map { it.copy(range = coordinates.toSource(it.range)) },
                    collected.methodUsages.map { it.copy(range = coordinates.toSource(it.range)) },
                    collected.peripheralLookups.map { it.copy(range = coordinates.toSource(it.range)) },
                )
            }
        val presentation =
            SnapshotPresentation.create(
                query.identity,
                snapshot.sourceLengthsUtf16,
                diagnostics = editor.diagnostics,
                semanticTokens = editor.semanticTokens,
                limits =
                    EditorPresentationLimits(
                        maxDiagnostics = limits.diagnostics,
                        maxDiagnosticMessageUtf8Bytes = limits.diagnosticTextBytes,
                        maxSemanticTokens = limits.semanticTokens,
                    ),
                methodUsages = editor.methodUsages,
                peripheralLookups = editor.peripheralLookups,
            )
        return AnalysisResult.Presentation(query.identity, presentation, query.includeDiagnostics)
    }
}

private data class PresentationParts(
    val diagnostics: List<ru.lazyhat.compukters.ide.analysis.EditorDiagnostic>,
    val semanticTokens: List<ru.lazyhat.compukters.ide.analysis.SemanticToken>,
    val methodUsages: List<ru.lazyhat.compukters.ide.analysis.MethodUsageCount>,
    val peripheralLookups: List<ru.lazyhat.compukters.ide.analysis.PeripheralLookup>,
)

internal class AnalysisOutputLimitException(
    message: String,
) : RuntimeException(message)
