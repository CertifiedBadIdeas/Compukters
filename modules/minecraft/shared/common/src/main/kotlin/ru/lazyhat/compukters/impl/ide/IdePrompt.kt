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
 */

package ru.lazyhat.compukters.impl.ide

import ru.lazyhat.compukters.ide.client.state.IdeCommand
import ru.lazyhat.compukters.ide.git.GitCancellation
import ru.lazyhat.compukters.ide.git.GitCredentialCheck
import ru.lazyhat.compukters.ide.git.GitCredentialScope
import ru.lazyhat.compukters.ide.git.GitCredentials
import ru.lazyhat.compukters.ide.git.GitOperation
import ru.lazyhat.compukters.ide.git.GitRemote
import ru.lazyhat.compukters.ide.project.fs.ProjectPath
import java.util.concurrent.CompletableFuture

sealed interface IdePromptKind {
    data object CreateProject : IdePromptKind

    data object OpenExisting : IdePromptKind

    data object CloneRemote : IdePromptKind

    data class CloneName(
        val remote: String,
    ) : IdePromptKind

    data object GitRemoteUrl : IdePromptKind

    data object GitBranch : IdePromptKind

    data object GitCommitMessage : IdePromptKind

    data class GitCommitName(
        val message: String,
    ) : IdePromptKind

    data class GitCommitEmail(
        val message: String,
        val name: String,
    ) : IdePromptKind

    data object GitServer : IdePromptKind

    data class GitUsername(
        val scope: GitCredentialScope = GitCredentialScope.GITHUB,
    ) : IdePromptKind

    data class GitToken(
        val username: String,
        val scope: GitCredentialScope = GitCredentialScope.GITHUB,
    ) : IdePromptKind

    data object CreateText : IdePromptKind

    data object CreateDirectory : IdePromptKind

    data class RenameProject(
        val directoryName: String,
    ) : IdePromptKind

    data class RenamePeripheral(
        val name: String,
    ) : IdePromptKind

    data object RenameSymbol : IdePromptKind

    data class Rename(
        val source: ProjectPath,
        val move: Boolean = false,
        val directory: Boolean = false,
    ) : IdePromptKind
}

data class IdePromptState(
    val kind: IdePromptKind,
    val value: String,
    val error: String? = null,
    val checkingToken: Boolean = false,
    val tokenCheck: GitCredentialCheck? = null,
    val field: IdeTextFieldView = IdeTextFieldView(value, masked = kind is IdePromptKind.GitToken),
) {
    val title: String get() =
        when (val kind = kind) {
            IdePromptKind.CreateProject -> "Create project"
            IdePromptKind.OpenExisting -> "Open existing project · absolute directory"
            IdePromptKind.CloneRemote -> "Clone repository · HTTPS URL"
            is IdePromptKind.CloneName -> "Clone repository · local project name"
            IdePromptKind.GitRemoteUrl -> "Set origin · HTTPS URL"
            IdePromptKind.GitBranch -> "Create and switch branch · name"
            IdePromptKind.GitCommitMessage -> "Commit staged changes · message"
            is IdePromptKind.GitCommitName -> "Commit author · name"
            is IdePromptKind.GitCommitEmail -> "Commit author · email"
            IdePromptKind.GitServer -> "HTTPS authentication · server"
            is IdePromptKind.GitUsername -> "HTTPS authentication · ${kind.scope.authority}"
            is IdePromptKind.GitToken -> "HTTPS token · ${kind.scope.authority}"
            IdePromptKind.CreateText -> "Create text file"
            IdePromptKind.CreateDirectory -> "Create directory"
            is IdePromptKind.Rename -> if (kind.move) "Move ${kind.source.value}" else "Rename ${kind.source.value}"
            is IdePromptKind.RenameProject -> "Rename project folder · ${kind.directoryName}"
            is IdePromptKind.RenamePeripheral -> "Rename device · ${kind.name}"
            IdePromptKind.RenameSymbol -> "Rename symbol · new name"
        }
    val fieldLabel: String get() =
        when (kind) {
            IdePromptKind.CreateProject, is IdePromptKind.CloneName -> "Directory name"
            IdePromptKind.OpenExisting -> "Absolute directory path"
            IdePromptKind.CloneRemote, IdePromptKind.GitRemoteUrl -> "HTTPS URL"
            IdePromptKind.GitBranch -> "Branch name"
            IdePromptKind.GitCommitMessage -> "Commit message"
            is IdePromptKind.GitCommitName -> "Author name"
            is IdePromptKind.GitCommitEmail -> "Author email"
            IdePromptKind.GitServer -> "HTTPS server URL"
            is IdePromptKind.GitUsername -> "Username"
            is IdePromptKind.GitToken -> "Token"
            IdePromptKind.CreateText -> "File path"
            IdePromptKind.CreateDirectory -> "Directory path"
            is IdePromptKind.Rename -> if (kind.move) "Destination path" else "New name"
            is IdePromptKind.RenameProject -> "New directory name"
            is IdePromptKind.RenamePeripheral -> "New device name"
            IdePromptKind.RenameSymbol -> "New name"
        }
    val displayValue: String get() = if (kind is IdePromptKind.GitToken) "•".repeat(value.length.coerceAtMost(48)) else value

    override fun toString(): String = "IdePromptState(title=$title, value=$displayValue, error=$error)"
}

class IdePromptController {
    var state: IdePromptState? = null
        private set

    private var field: IdeTextField? = null
    private var tokenFuture: CompletableFuture<GitCredentialCheck>? = null
    private var tokenCancellation: GitCancellation? = null

    fun checkToken(check: (GitCredentials, GitCancellation) -> CompletableFuture<GitCredentialCheck>) {
        val current = state ?: return
        val kind = current.kind as? IdePromptKind.GitToken ?: return
        if (current.checkingToken) return
        val token = current.value.trim().toCharArray()
        if (token.isEmpty()) {
            error("Enter a token")
            return
        }
        val credentials = GitCredentials(kind.username, token, kind.scope)
        token.fill('\u0000')
        val cancellation = GitCancellation()
        tokenCancellation = cancellation
        state = current.copy(checkingToken = true, tokenCheck = null, error = null)
        tokenFuture =
            try {
                check(credentials, cancellation).whenComplete { _, _ -> credentials.close() }
            } catch (_: Exception) {
                credentials.close()
                CompletableFuture.completedFuture(GitCredentialCheck(false, "Token check failed · retry"))
            }
    }

    fun pollTokenCheck() {
        val pending = tokenFuture ?: return
        if (!pending.isDone) return
        tokenFuture = null
        tokenCancellation = null
        val result = runCatching { pending.join() }.getOrElse { GitCredentialCheck(false, "Token check failed · retry") }
        state = state?.copy(checkingToken = false, tokenCheck = result)
    }

    private fun cancelTokenCheck() {
        tokenCancellation?.cancel()
        tokenCancellation = null
        tokenFuture = null
    }

    private var authorName = ""
    private var authorEmail = ""

    fun open(
        kind: IdePromptKind,
        initial: String = "",
    ) {
        cancelTokenCheck()
        field?.close()
        val editor = IdeTextField(initial, maximum(kind), kind is IdePromptKind.GitToken)
        if (kind is IdePromptKind.Rename && !kind.move) {
            val dot = initial.lastIndexOf('.')
            editor.selectPrefix(if (!kind.directory && dot > 0) dot else initial.length)
        }
        field = editor
        val view = editor.view()
        state = IdePromptState(kind, view.text, field = view)
    }

    private fun synchronize(clearError: Boolean = false) {
        val current = state ?: return
        val view = field?.view() ?: return
        val changed = current.value != view.text
        if (changed) cancelTokenCheck()
        state =
            current.copy(
                value = view.text,
                field = view,
                error = if (clearError) null else current.error,
                checkingToken = current.checkingToken && !changed,
                tokenCheck = current.tokenCheck.takeUnless { changed },
            )
    }

    fun type(text: String): Boolean {
        val editor = field ?: return false
        editor.type(text)
        synchronize(clearError = true)
        return true
    }

    fun keyPressed(
        event: IdeKeyInput,
        readClipboard: () -> String,
        writeClipboard: (String) -> Unit,
    ): Boolean {
        val editor = field ?: return false
        val before = editor.view().text
        editor.keyPressed(event, readClipboard, writeClipboard)
        synchronize(clearError = before != editor.view().text)
        return true
    }

    fun backspace(): Boolean = keyPressed(IdeKeyInput(IdeKeyCode.BACKSPACE), { "" }, {})

    fun admitLayout(panel: IdeRect) {
        field?.layout(IdePromptGeometry.compute(panel).field)
        synchronize()
    }

    fun press(
        x: Double,
        y: Double,
        panel: IdeRect,
        shift: Boolean,
        doubleClick: Boolean,
    ): Boolean {
        val handled = field?.press(x, y, IdePromptGeometry.compute(panel).field, shift, doubleClick) == true
        synchronize()
        return handled
    }

    fun drag(
        x: Double,
        panel: IdeRect,
    ) {
        field?.drag(x, IdePromptGeometry.compute(panel).field)
        synchronize()
    }

    fun release() {
        field?.release()
    }

    fun scroll(
        x: Double,
        y: Double,
        panel: IdeRect,
        columns: Int,
    ) {
        if (IdePromptGeometry.compute(panel).field.containsPoint(x, y)) field?.scroll(columns)
        admitLayout(panel)
    }

    fun cancel(): Boolean {
        if (state == null) return false
        cancelTokenCheck()
        field?.close()
        field = null
        state = null
        return true
    }

    fun error(message: String) {
        state = state?.copy(error = message)
    }

    fun confirm(): IdeCommand? {
        val current = state ?: return null
        val value = current.value.trim()
        if (value.isEmpty()) {
            state = current.copy(error = "Value must not be blank")
            return null
        }
        val command =
            runCatching {
                when (val kind = current.kind) {
                    IdePromptKind.CreateProject -> {
                        IdeCommand.CreateProject(value)
                    }

                    IdePromptKind.OpenExisting -> {
                        IdeCommand.ImportProject(value)
                    }

                    IdePromptKind.CloneRemote -> {
                        GitRemote.requireHttps(value)
                        open(IdePromptKind.CloneName(value), value.substringAfterLast('/').removeSuffix(".git"))
                        return null
                    }

                    is IdePromptKind.CloneName -> {
                        IdeCommand.CloneProject(value, kind.remote)
                    }

                    IdePromptKind.GitRemoteUrl -> {
                        GitRemote.requireHttps(value)
                        IdeCommand.Git(GitOperation.SetRemote(value))
                    }

                    IdePromptKind.GitBranch -> {
                        IdeCommand.Git(GitOperation.CreateBranch(value))
                    }

                    IdePromptKind.GitCommitMessage -> {
                        open(IdePromptKind.GitCommitName(value), authorName)
                        return null
                    }

                    is IdePromptKind.GitCommitName -> {
                        open(IdePromptKind.GitCommitEmail(kind.message, value), authorEmail)
                        return null
                    }

                    is IdePromptKind.GitCommitEmail -> {
                        require('@' in value && value.none { it.isWhitespace() || it == '<' || it == '>' }) { "Enter an email address" }
                        authorName = kind.name
                        authorEmail = value
                        IdeCommand.Git(GitOperation.Commit(kind.message, kind.name, value))
                    }

                    IdePromptKind.GitServer -> {
                        open(IdePromptKind.GitUsername(GitCredentialScope.fromRemote(value)))
                        return null
                    }

                    is IdePromptKind.GitUsername -> {
                        open(IdePromptKind.GitToken(value, kind.scope))
                        return null
                    }

                    is IdePromptKind.GitToken -> {
                        val token = value.toCharArray()
                        try {
                            IdeCommand.SetGitCredentials(GitCredentials(kind.username, token, kind.scope))
                        } finally {
                            token.fill('\u0000')
                        }
                    }

                    IdePromptKind.CreateText -> {
                        IdeCommand.CreateText(ProjectPath.file(value))
                    }

                    IdePromptKind.CreateDirectory -> {
                        IdeCommand.CreateDirectory(ProjectPath.file(value))
                    }

                    is IdePromptKind.Rename -> {
                        val parent = kind.source.value.substringBeforeLast('/', "")
                        if (!kind.move) require('/' !in value && '\\' !in value) { "Enter a name or use Move" }
                        val path = if (kind.move || parent.isEmpty()) value else "$parent/$value"
                        IdeCommand.Rename(kind.source, ProjectPath.file(path))
                    }

                    is IdePromptKind.RenameProject -> {
                        require(
                            value.isNotBlank() && value != "." && value != ".." && value.none { it == '/' || it == '\\' },
                        ) { "Enter one directory name" }
                        IdeCommand.RenameProject(kind.directoryName, value)
                    }

                    is IdePromptKind.RenamePeripheral -> {
                        return null
                    }

                    IdePromptKind.RenameSymbol -> {
                        require(
                            value.encodeToByteArray().size <= ru.lazyhat.compukters.ide.analysis.MAX_RENAME_NAME_BYTES,
                        ) { "Name is too long" }
                        IdeCommand.RenameSymbol(value)
                    }
                }
            }.getOrElse { failure ->
                state = current.copy(error = failure.message ?: "Invalid name")
                return null
            }
        cancel()
        return command
    }

    private fun maximum(kind: IdePromptKind): Int =
        when (kind) {
            IdePromptKind.OpenExisting, IdePromptKind.CloneRemote, IdePromptKind.GitRemoteUrl, is IdePromptKind.GitToken -> 4096
            is IdePromptKind.RenamePeripheral -> 32
            else -> MAXIMUM_CODE_UNITS
        }

    private companion object {
        const val MAXIMUM_CODE_UNITS = 256
    }
}
