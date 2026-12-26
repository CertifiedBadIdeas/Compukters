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

package ru.lazyhat.compukters.impl.ide

import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisState
import ru.lazyhat.compukters.ide.client.build.IdeBuildFailureKind
import ru.lazyhat.compukters.ide.client.build.IdeBuildState
import ru.lazyhat.compukters.ide.client.files.IdeComputerTransferState
import ru.lazyhat.compukters.ide.client.state.IdeBusyOperation
import ru.lazyhat.compukters.ide.client.state.IdeEditorView
import ru.lazyhat.compukters.ide.client.state.IdeToolingState
import ru.lazyhat.compukters.ide.client.state.IdeWorkspaceView
import ru.lazyhat.compukters.ide.client.target.IdeTargetState
import kotlin.time.Duration.Companion.milliseconds

/** Complete status projection; compact rendering never discards the underlying messages. */
internal object IdeStatusBar {
    private const val ANALYZING_PROJECT = "Analyzing project…"

    fun messages(
        workspace: IdeWorkspaceView,
        targetState: IdeTargetState,
        toolingState: IdeToolingState,
        busy: Set<IdeBusyOperation>,
    ): List<String> {
        val editor = workspace.editor as? IdeEditorView.Text
        val parts = linkedSetOf(activity(workspace, targetState, toolingState, busy))
        parts += metadata(workspace)
        editor?.let {
            parts += "UTF-16 ${editor.caretUtf16}"
            val analysis = editor.analysis
            if (analyzing(editor)) parts += ANALYZING_PROJECT
            if (analysis is IdeAnalysisState.Unavailable) {
                parts += analysis.status
                parts += analysis.detail
            }
        }
        when (val build = workspace.build) {
            is IdeBuildState.Succeeded -> parts += "Artifact ${build.bytes} B · ${if (build.cacheHit) "cache hit" else "compiled"}"
            is IdeBuildState.Failed -> parts += build.detail
            is IdeBuildState.Compiling -> parts += "Building…"
            is IdeBuildState.Saving -> parts += "Saving…"
            else -> Unit
        }
        if (IdeBusyOperation.Format in busy) parts += "Formatting…"
        targetStatus(targetState)?.let(parts::add)
        when (toolingState) {
            IdeToolingState.Preparing -> parts += "Kotlin tooling is starting…"
            is IdeToolingState.Unavailable -> parts += toolingState.detail
            IdeToolingState.Ready -> Unit
        }
        workspace.status?.takeUnless { it.fromAnalysis }?.let { parts += it.message }
        when (val transfer = workspace.computerTransfer) {
            IdeComputerTransferState.Idle -> {
                Unit
            }

            is IdeComputerTransferState.Downloading -> {
                parts +=
                    "Copying ${transfer.progress.filesComplete}/${transfer.progress.filesTotal} · ${transfer.progress.bytesComplete}/${transfer.progress.bytesTotal} B"
            }

            is IdeComputerTransferState.ConfirmationRequired -> {
                parts += "Copy ready · confirmation required"
            }

            is IdeComputerTransferState.Failed -> {
                parts += transfer.detail
            }
        }
        return parts.toList()
    }

    private fun metadata(workspace: IdeWorkspaceView): List<String> {
        val parts = linkedSetOf<String>()
        val errors = workspace.diagnostics.errors
        val warnings = workspace.diagnostics.warnings
        parts += "$errors ${if (errors == 1) "error" else "errors"} · $warnings ${if (warnings == 1) "warning" else "warnings"}"
        (workspace.editor as? IdeEditorView.Text)?.let { editor ->
            parts +=
                if (editor.readOnly) {
                    "Read-only"
                } else if (editor.conflict) {
                    "Conflict"
                } else if (editor.dirty) {
                    "Modified"
                } else {
                    "Saved"
                }
        }
        return parts.toList()
    }

    fun draw(
        output: IdeDrawBuilder,
        geometry: IdeRenderGeometry,
        workspace: IdeWorkspaceView,
        target: IdeTargetState,
        tooling: IdeToolingState,
        busy: Set<IdeBusyOperation>,
    ) {
        val bounds = geometry.status
        val details = IdeRect(bounds.right - 58, bounds.top + 1, bounds.right - 4, bounds.bottom - 1)
        output.target(IdeHitAction.StatusDetails, details, true, "Full status details", style = IdeControlStyle.Ghost)
        output.buttonLabel(IdeTextKind.Status, "Details", details, IdeColors.ACCENT)
        val editor = workspace.editor as? IdeEditorView.Text
        val parts = metadata(workspace)
        val position = if (editor != null && bounds.width >= 580) caretPosition(editor) else null
        val metadata = (parts + listOfNotNull(position)).joinToString(" · ")
        val available = (details.left - bounds.left - 14).coerceAtLeast(0)
        val metadataWidth = minOf(output.uiWidth(metadata), available / 2)
        val metadataBounds = IdeRect(bounds.left + 6, bounds.top, bounds.left + 6 + metadataWidth, bounds.bottom)
        output.ui(
            IdeTextKind.Status,
            output.fitUi(metadata, metadataWidth),
            metadataBounds.left,
            geometry.font.centeredCellTop(bounds),
            when {
                workspace.diagnostics.errors > 0 -> IdeColors.ERROR
                workspace.diagnostics.warnings > 0 -> IdeColors.WARNING
                else -> IdeColors.MUTED
            },
            metadataBounds,
        )
        val activityBounds = IdeRect(metadataBounds.right + 8, bounds.top, details.left - 4, bounds.bottom)
        val activity = output.fitUi(activity(workspace, target, tooling, busy).lineSequence().first(), activityBounds.width)
        output.ui(
            IdeTextKind.Status,
            activity,
            activityBounds.right - output.uiWidth(activity),
            geometry.font.centeredCellTop(bounds),
            IdeColors.MUTED,
            activityBounds,
        )
    }

    private fun caretPosition(editor: IdeEditorView.Text): String? {
        val row = editor.visibleLineStartsUtf16.indexOfLast { it <= editor.caretUtf16 }
        if (row < 0) return null
        val local = editor.caretUtf16 - editor.visibleLineStartsUtf16[row]
        val line = editor.visibleLines[row]
        if (local > line.length) return null
        val column = IdeSourceColumns.columnAt(line, local)
        return "Ln ${editor.firstVisibleLine + row + 1}, Col ${column + 1}"
    }

    private fun analyzing(editor: IdeEditorView.Text?): Boolean =
        editor?.analysis?.projectAnalysisStarted?.let { it.elapsedNow() >= 200.milliseconds } == true

    private fun activity(
        workspace: IdeWorkspaceView,
        target: IdeTargetState,
        tooling: IdeToolingState,
        busy: Set<IdeBusyOperation>,
    ): String =
        when {
            workspace.build is IdeBuildState.Compiling -> {
                "Building…"
            }

            IdeBusyOperation.Resolve in busy -> {
                "Syncing project…"
            }

            workspace.build is IdeBuildState.Preparing -> {
                "Preparing build…"
            }

            workspace.build is IdeBuildState.Saving || IdeBusyOperation.Save in busy -> {
                "Saving…"
            }

            IdeBusyOperation.Format in busy -> {
                "Formatting…"
            }

            workspace.computerTransfer is IdeComputerTransferState.Downloading -> {
                "Copying files…"
            }

            workspace.computerTransfer is IdeComputerTransferState.ConfirmationRequired -> {
                "Copy ready · confirmation required"
            }

            workspace.computerTransfer is IdeComputerTransferState.Failed -> {
                "Copy failed"
            }

            target is IdeTargetState.Failed || target is IdeTargetState.Detached -> {
                "Target unavailable"
            }

            tooling is IdeToolingState.Preparing -> {
                "Kotlin tooling is starting…"
            }

            tooling is IdeToolingState.Unavailable -> {
                "Kotlin tooling unavailable"
            }

            workspace.build is IdeBuildState.Failed -> {
                val failure = workspace.build as IdeBuildState.Failed
                if (failure.kind == IdeBuildFailureKind.Cancelled) failure.detail else "Build failed"
            }

            workspace.syncHint != null -> {
                checkNotNull(workspace.syncHint)
            }

            analyzing(workspace.editor as? IdeEditorView.Text) -> {
                ANALYZING_PROJECT
            }

            (workspace.editor as? IdeEditorView.Text)?.analysis is IdeAnalysisState.Unavailable -> {
                "Analysis unavailable"
            }

            target is IdeTargetState.Attaching || target is IdeTargetState.Uploading ||
                target is IdeTargetState.Observing || target is IdeTargetState.Deploying || target is IdeTargetState.Submitting -> {
                checkNotNull(targetStatus(target))
            }

            workspace.status != null -> {
                checkNotNull(workspace.status).message
            }

            targetStatus(target) != null -> {
                checkNotNull(targetStatus(target))
            }

            workspace.build is IdeBuildState.Succeeded -> {
                val build = workspace.build as IdeBuildState.Succeeded
                "Artifact ${build.bytes} B · ${if (build.cacheHit) "cache hit" else "compiled"}"
            }

            else -> {
                "Ready"
            }
        }
}
