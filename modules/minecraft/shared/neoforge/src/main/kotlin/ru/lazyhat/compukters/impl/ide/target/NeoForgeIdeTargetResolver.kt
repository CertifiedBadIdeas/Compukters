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

package ru.lazyhat.compukters.impl.ide.target

import net.minecraft.server.MinecraftServer
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import ru.lazyhat.compukters.ide.client.target.IdeTargetCapabilities
import ru.lazyhat.compukters.ide.client.target.IdeTargetClaim
import ru.lazyhat.compukters.ide.client.target.IdeTargetFailure
import ru.lazyhat.compukters.ide.client.target.IdeTargetFailureKind
import ru.lazyhat.compukters.ide.client.target.IdeTargetProfileId
import ru.lazyhat.compukters.ide.compiler.profile.TargetCompileProfileIdentity
import ru.lazyhat.compukters.impl.compat.compuktersIdentifier
import ru.lazyhat.compukters.impl.compiler.NeoForgeCompilerServices
import ru.lazyhat.compukters.impl.network.awaitServerResult
import ru.lazyhat.compukters.impl.terminal.TerminalNetwork
import ru.lazyhat.compukters.impl.terminal.TerminalTarget
import ru.lazyhat.compukters.minecraft.computer.ComputerBlockEntity
import java.util.UUID

internal class NeoForgeIdeTargetResolver(
    private val server: MinecraftServer,
) : IdeTargetClaimResolver {
    override fun resolve(
        player: UUID,
        claim: IdeTargetClaim,
    ): IdeClaimResolution {
        val serverPlayer = server.playerList.getPlayer(player) ?: return rejected("Player is no longer connected")
        val origin = IdeTargetClaimCodec.decode(claim) ?: return rejected("Target claim is malformed")
        if (origin.dimension !=
            serverPlayer
                .level()
                .dimension()
                .compuktersIdentifier()
                .toString()
        ) {
            return rejected("Target is in another dimension")
        }
        val entity =
            when (origin) {
                is IdeTargetClaimOrigin.Terminal -> {
                    TerminalNetwork.viewedComputer(serverPlayer, origin.position, origin.machineId)
                }

                is IdeTargetClaimOrigin.Crosshair -> {
                    val hit = serverPlayer.pick(serverPlayer.blockInteractionRange(), 1.0f, false) as? BlockHitResult
                    if (hit?.type != HitResult.Type.BLOCK ||
                        hit.blockPos != origin.position
                    ) {
                        return rejected("Target computer is not interactable")
                    }
                    serverPlayer.level().getBlockEntity(origin.position) as? ComputerBlockEntity
                }
            } ?: return rejected("Target computer is unavailable")
        val housing = entity.trackHousing()
        // Starts boot without waiting; target operations are ordered behind it in the actor mailbox.
        entity.prepareTerminalAsync()
        val machineId = entity.terminalMachineId ?: return rejected("Target VM is unavailable")
        val profile = NeoForgeCompilerServices.targetProfile(server)
        val dimension =
            serverPlayer
                .level()
                .dimension()
                .compuktersIdentifier()
                .toString()
        val position = entity.blockPos
        return IdeClaimResolution.Resolved(
            IdeResolvedTarget(
                machineIdentity = "$dimension:${position.x},${position.y},${position.z}:$machineId",
                profileId = IdeTargetProfileId(TargetCompileProfileIdentity.of(profile).hash),
                profile = profile,
                capabilities =
                    IdeTargetCapabilities(
                        writableFileSystem = true,
                        canonicalInput = true,
                        terminal = true,
                        readableFileSystem = true,
                    ),
                displayName = "Computer ${position.x}, ${position.y}, ${position.z}",
                computerId = entity.computerId().let { java.util.UUID(it.highBits, it.lowBits) },
                alive = {
                    val body = housing()
                    !body.isRemoved && body.level === serverPlayer.level() &&
                        (body.cargoInventory() == null || TerminalTarget.withinReach(serverPlayer, body.blockPos)) &&
                        serverPlayer.level().getBlockEntity(body.blockPos) === body &&
                        body.terminalMachineId == machineId
                },
                deployment =
                    IdeTargetDeploymentOperations(
                        verifyForDeploy = { housing().verifyForDeployAsync(it).awaitServerResult() },
                        executableRevision = { housing().executableRevisionAsync(it).awaitServerResult() },
                        deploy = { path, expected, candidate -> housing().deployAsync(path, expected, candidate).awaitServerResult() },
                        submitCanonicalLine = { housing().submitCanonicalLineAsync(it).awaitServerResult() },
                    ),
                terminal =
                    IdeTargetTerminalOperations(
                        machineId = { housing().terminalMachineId },
                        fullState = { housing().terminalFullStateAsync().awaitServerResult() },
                        changesSince = { housing().terminalChangesSinceAsync(it).awaitServerResult() },
                        submitKey = {
                            key,
                            action,
                            modifiers,
                            ->
                            housing().submitTerminalKeyAsync(key, action, modifiers).awaitServerResult()
                        },
                        submitText = { housing().submitTerminalTextAsync(it).awaitServerResult() },
                    ),
                renamePeripheral = { device, expected, requested ->
                    ru.lazyhat.compukters.minecraft.peripheral.IdePeripheralDiscovery.rename(
                        serverPlayer.level() as net.minecraft.server.level.ServerLevel,
                        housing().blockPos,
                        device,
                        expected,
                        requested,
                    )
                },
                namedPeripherals = { includeUnavailable ->
                    ru.lazyhat.compukters.minecraft.peripheral.IdePeripheralDiscovery.snapshot(
                        serverPlayer.level() as net.minecraft.server.level.ServerLevel,
                        housing().blockPos,
                        includeUnavailable,
                    )
                },
                fileSystem =
                    IdeTargetFileSystemOperations(
                        stat = { housing().fileStatAsync(it).awaitServerResult() },
                        list = { path, startAfter, maximumEntries ->
                            housing().fileListAsync(path, startAfter, maximumEntries).awaitServerResult()
                        },
                        read = { path, offset, maximumBytes, generation ->
                            housing().fileReadAsync(path, offset, maximumBytes, generation).awaitServerResult()
                        },
                    ),
            ),
        )
    }

    private fun rejected(detail: String) = IdeClaimResolution.Rejected(IdeTargetFailure(IdeTargetFailureKind.Permission, detail))
}
