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
import ru.lazyhat.compukters.ide.project.fs.ProjectPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IdePromptTest {
    @Test
    fun `token check stays in the prompt and editing or cancelling discards late results`() {
        val prompt = IdePromptController()
        prompt.open(IdePromptKind.GitToken("player"), "  github_pat_example\n")
        val pending = java.util.concurrent.CompletableFuture<ru.lazyhat.compukters.ide.git.GitCredentialCheck>()
        prompt.checkToken { credentials, _ ->
            assertEquals("github_pat_example", credentials.token().concatToString())
            pending
        }
        kotlin.test.assertTrue(prompt.state!!.checkingToken)
        pending.complete(
            ru.lazyhat.compukters.ide.git
                .GitCredentialCheck(true, "Token is valid"),
        )
        prompt.pollTokenCheck()
        kotlin.test.assertTrue(prompt.state!!.tokenCheck!!.valid)
        kotlin.test.assertFalse(prompt.state!!.checkingToken)
        prompt.type("x")
        assertNull(prompt.state!!.tokenCheck)
        val stale = java.util.concurrent.CompletableFuture<ru.lazyhat.compukters.ide.git.GitCredentialCheck>()
        prompt.checkToken { _, _ -> stale }
        prompt.cancel()
        prompt.open(IdePromptKind.GitToken("other"))
        stale.complete(
            ru.lazyhat.compukters.ide.git
                .GitCredentialCheck(true, "Token is valid"),
        )
        prompt.pollTokenCheck()
        assertNull(prompt.state!!.tokenCheck)
    }

    @Test
    fun `project folder rename accepts a single name and preserves the catalog identity`() {
        val prompt = IdePromptController()
        prompt.open(IdePromptKind.RenameProject("old"), "new")
        assertEquals(
            ru.lazyhat.compukters.ide.client.state.IdeCommand
                .RenameProject("old", "new"),
            prompt.confirm(),
        )
        prompt.open(IdePromptKind.RenameProject("old"), "../escape")
        assertEquals(null, prompt.confirm())
        assertTrue(prompt.state?.error != null)
    }

    @Test
    fun `clone and commit forms emit commands only after all fields are admitted`() {
        val prompt = IdePromptController()
        prompt.open(IdePromptKind.CloneRemote, "https://example.com/team/demo.git")
        assertNull(prompt.confirm())
        assertEquals("demo", prompt.state?.value)
        assertEquals(IdeCommand.CloneProject("demo", "https://example.com/team/demo.git"), prompt.confirm())
        prompt.open(IdePromptKind.CloneRemote, "https://user:secret@example.com/demo.git")
        assertNull(prompt.confirm())
        assertNotNull(prompt.state?.error)
        prompt.open(IdePromptKind.GitCommitMessage, "Add program")
        assertNull(prompt.confirm())
        prompt.type("Player")
        assertNull(prompt.confirm())
        prompt.type("player@example.com")
        assertEquals(
            IdeCommand.Git(
                ru.lazyhat.compukters.ide.git.GitOperation
                    .Commit("Add program", "Player", "player@example.com"),
            ),
            prompt.confirm(),
        )
    }

    @Test
    fun `authentication masks token and trims clipboard whitespace without retaining prompt`() {
        val prompt = IdePromptController()
        prompt.open(IdePromptKind.GitUsername(), "player")
        assertNull(prompt.confirm())
        prompt.type(" token value ")
        kotlin.test.assertFalse(prompt.state.toString().contains("token value"))
        kotlin.test.assertFalse(prompt.state!!.displayValue.contains("token value"))
        val command = prompt.confirm() as IdeCommand.SetGitCredentials
        assertNull(prompt.state)
        assertEquals("token value", command.credentials!!.token().concatToString())
        command.credentials!!.close()
    }

    @Test
    fun `authentication server scope survives username validation and save without appearing as a token`() {
        val prompt = IdePromptController()
        prompt.open(IdePromptKind.GitServer, "https://Git.Example.org:8443/repo")
        assertNull(prompt.confirm())
        prompt.type("player")
        assertNull(prompt.confirm())
        assertTrue(prompt.state!!.title.contains("git.example.org:8443"))
        prompt.type("test-secret")
        var checkedServer: String? = null
        prompt.checkToken { credentials, _ ->
            checkedServer = credentials.scope.authority
            java.util.concurrent.CompletableFuture.completedFuture(
                ru.lazyhat.compukters.ide.git
                    .GitCredentialCheck(false, "Check unavailable", canSave = true),
            )
        }
        prompt.pollTokenCheck()
        assertEquals("git.example.org:8443", checkedServer)
        assertFalse(prompt.state.toString().contains("test-secret"))
        assertFalse(
            prompt.state!!
                .field
                .toString()
                .contains("test-secret"),
        )
        val command = prompt.confirm() as IdeCommand.SetGitCredentials
        assertEquals(checkedServer, command.credentials!!.scope.authority)
        assertTrue(command.credentials!!.scope.matches("https://git.example.org:8443/other/repo"))
        assertFalse(command.credentials!!.scope.matches("https://git.example.org/other/repo"))
        command.credentials!!.close()
        assertNull(prompt.state)
    }

    @Test
    fun `symbol rename prompt emits refactoring not filesystem mutation`() {
        val prompt = IdePromptController()
        prompt.open(IdePromptKind.RenameSymbol)
        prompt.type("renamed")
        assertEquals(IdeCommand.RenameSymbol("renamed"), prompt.confirm())
        prompt.open(IdePromptKind.RenameSymbol)
        prompt.type("я".repeat(129))
        assertNull(prompt.confirm())
        assertNotNull(prompt.state?.error)
    }

    @Test
    fun `project prompt rejects blank names and emits create command`() {
        val prompt = IdePromptController()
        prompt.open(IdePromptKind.CreateProject, "   ")

        assertNull(prompt.confirm())
        assertNotNull(prompt.state?.error)

        prompt.type("demo")
        assertEquals(IdeCommand.CreateProject("demo"), prompt.confirm())
        assertNull(prompt.state)
    }

    @Test
    fun `rename prompt keeps source and removes supplementary characters atomically`() {
        val prompt = IdePromptController()
        val source = ProjectPath.file("src/main.kt")
        prompt.open(IdePromptKind.Rename(source, move = true), "src/new😀")

        prompt.backspace()

        assertEquals("src/new", prompt.state?.value)
        assertEquals(IdeCommand.Rename(source, ProjectPath.file("src/new")), prompt.confirm())
    }

    @Test
    fun `prompt never truncates through a surrogate pair`() {
        val prompt = IdePromptController()
        prompt.open(IdePromptKind.CreateText, "a".repeat(255))

        prompt.type("😀")

        assertEquals("a".repeat(255), prompt.state?.value)
    }

    @Test
    fun `prompt editing clears validation and isolates history between steps`() {
        val prompt = IdePromptController()

        fun key(
            code: Int,
            modifiers: Int = 0,
        ) = prompt.keyPressed(IdeKeyInput(code, modifiers), { "" }, {})
        prompt.open(IdePromptKind.CloneRemote, "invalid")
        assertNull(prompt.confirm())
        assertNotNull(prompt.state?.error)
        key(IdeKeyCode.HOME)
        assertNotNull(prompt.state?.error)
        key(IdeKeyCode.A, IdeModifier.CONTROL)
        prompt.type("https://example.com/demo.git")
        assertNull(prompt.state?.error)
        assertNull(prompt.confirm())
        assertEquals("demo", prompt.state?.value)
        key(IdeKeyCode.Z, IdeModifier.CONTROL)
        assertEquals("demo", prompt.state?.value)
        key(IdeKeyCode.HOME)
        prompt.type("my-")
        assertEquals(IdeCommand.CloneProject("my-demo", "https://example.com/demo.git"), prompt.confirm())
        assertNull(prompt.state)
        prompt.open(IdePromptKind.CreateProject, "new")
        prompt.cancel()
        assertTrue(!prompt.type("ignored"))
        assertNull(prompt.state)
    }
}
