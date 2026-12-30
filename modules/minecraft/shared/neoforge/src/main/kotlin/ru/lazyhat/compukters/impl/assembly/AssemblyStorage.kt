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

package ru.lazyhat.compukters.impl.assembly

import net.minecraft.core.BlockPos
import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.MenuProvider
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import ru.lazyhat.compukters.core.device.computer.ComputerHardware
import ru.lazyhat.compukters.core.device.computer.ProgramComputerFailure
import ru.lazyhat.compukters.core.device.computer.ProgramComputerState
import ru.lazyhat.compukters.core.device.computer.ProgramComputerStopReason
import ru.lazyhat.compukters.core.device.runtime.actor.ComputerBootProfile
import ru.lazyhat.compukters.core.device.runtime.actor.CpuLevel
import ru.lazyhat.compukters.core.device.runtime.actor.CpuProfile
import ru.lazyhat.compukters.core.device.runtime.actor.CpuUsage
import ru.lazyhat.compukters.core.device.runtime.program.BootStorage
import ru.lazyhat.compukters.core.device.runtime.program.ProgramFailure
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.impl.fs.NeoForgeWorldFileSystemStores
import ru.lazyhat.compukters.minecraft.computer.ComputerBlockEntity
import ru.lazyhat.compukters.minecraft.network.ComputerEthernetPanel
import ru.lazyhat.compukters.minecraft.network.EthernetStorage

internal enum class BootNotice(
    val key: String,
) {
    READY("ready"),
    NEW_DISK("new_disk"),
    INVALID_DISK("invalid_disk"),
    COOLING("cooling"),
    NO_POWER("no_power"),
    INSTALLING("installing"),
    STARTING("starting"),
    RUNNING("running"),
    START_FAILED("start_failed"),
    INSTALL_FAILED("install_failed"),
    OUT_OF_MEMORY("out_of_memory"),
    CRASHED("crashed"),
}

abstract class AssemblyStorage(
    pos: BlockPos,
    state: BlockState,
) : ComputerBlockEntity(Assembly.entityType, pos, state, NeoForgeWorldFileSystemStores.contextSource),
    MenuProvider,
    EthernetPanel,
    ComputerEthernetPanel {
    private var panelState: BlockState? = null
    private var cachedPorts = emptyList<PanelSocket>()
    internal val ports: List<PanelSocket>
        get() {
            if (panelState !== blockState) {
                cachedPorts = model.panel(blockPos, blockState)
                panelState = blockState
            }
            return cachedPorts
        }

    override fun socketAt(hit: BlockHitResult) = if (hit.blockPos == blockPos) ports.firstOrNull { it.contains(hit) } else null

    override fun socket(
        slot: Int,
        index: Int,
    ) = ports.firstOrNull { it.slot == slot && it.index == index }

    override fun ethernetIndex(hit: BlockHitResult) = socketAt(hit)?.index

    override fun ethernetCentre(index: Int) = socket(0, index)?.centre

    val model = (state.block as AssemblyBlock).model
    var hardware: ComputerHardware? = null
        private set
    val chassis: SimpleContainer =
        object : SimpleContainer(model.sockets.size) {
            override fun setChanged() {
                super.setChanged()
                componentsChanged()
            }
        }
    var powered = false
        private set
    internal val energy = PowerBuffer(PowerBuffer.CASE_CAPACITY)
    internal val port = PowerPort(this, energy)
    private val readyToStart: Boolean
        get() {
            val fuel = Part.of(model.stack(chassis, Socket.CPU))?.fuelPerTick?.takeIf { it > 0 } ?: ComputerHardware.NETTOP_FUEL
            return energy.stored >= 10 * CpuPower.forFuel(fuel).peak
        }

    private fun powerLost() {
        operatorId?.let { level?.getPlayerByUUID(it) }?.let {
            assemblyMessage(it, Component.translatable("assembly.$MOD.no_power"))
        }
        setPower(false)
    }

    private val heat = CpuHeat()
    val celsius get() = heat.celsius
    val cpuPercent get() = if (powered) heat.level.percent else 0
    internal val heatAlarm get() = if (powered) heat.level != CpuLevel.FULL else overheated && celsius >= CpuHeat.RESTART
    var overheated = false
        private set

    // Powered machines advance exclusively from fleet samples. An old scheduled tick can
    // still fire after the player has restarted the computer.
    private fun scheduleHeat() {
        val world = level as? ServerLevel ?: return
        if (!powered && celsius > CpuHeat.AMBIENT) {
            world.scheduleTick(blockPos, blockState.block, CpuHeat.INTERVAL)
        }
    }

    fun thermalTick() {
        if (powered || celsius == CpuHeat.AMBIENT) return
        val before = celsius
        val alarm = heatAlarm
        heat.cool(model.cooling(chassis))
        temperatureChanged(before, alarm)
        scheduleHeat()
    }

    private fun temperatureChanged(
        before: Int,
        alarm: Boolean,
    ) {
        if (before == celsius) return
        setChanged()
        // The menu synchronizes the sensor directly. Only the warning light needs a block update.
        if (alarm != heatAlarm) syncPanel()
    }

    internal fun sampleCpu(
        installed: ComputerHardware,
        usage: CpuUsage,
    ): CpuLevel {
        if (isRemoved || hardware !== installed || installed.integratedCpu) return CpuLevel.FULL
        val before = celsius
        val alarm = heatAlarm
        heat.sample(installed, usage)
        if (celsius >= CpuHeat.SHUTDOWN) {
            setPower(false, tripped = true)
        } else {
            temperatureChanged(before, alarm)
        }
        return heat.level
    }

    private var signals = PanelSignals()
    private var testUntil = 0L
    val testing get() = powered && (level?.gameTime ?: 0L) < testUntil
    val indicators get() = if (testing) PanelSignals.TEST else signals

    internal var assemblyRevision = 0L
        private set
    private var failure: BootNotice? = null
    private var started = false
    internal val bootNotice: BootNotice
        get() {
            if (powered) {
                if (runtimeState !is ProgramComputerState.PoweredOff) return BootNotice.RUNNING
                return if (storage?.install == true) BootNotice.INSTALLING else BootNotice.STARTING
            }
            if (overheated && celsius >= CpuHeat.RESTART) return BootNotice.COOLING
            if (!readyToStart) return BootNotice.NO_POWER
            return failure ?: driveNotice()
        }

    private var storage: BootStorage? = null
    protected var savedConfiguration: String? = null
        private set
    private var operatorId: java.util.UUID? = null
    override val powerEnabled get() = powered && storage != null

    override fun installedProfile(): ComputerBootProfile {
        val installed = checkNotNull(hardware)
        val profile = installed.bootProfile

        val cpu =
            CpuProfile(installed.nominalFuel, heat.level) { usage ->
                if (isRemoved || hardware !== installed) {
                    CpuLevel.FULL
                } else if (!energy.work(installed.nominalFuel, usage)) {
                    powerLost()
                    CpuLevel.FULL
                } else {
                    sampleCpu(installed, usage)
                }
            }
        return ComputerBootProfile(profile.ram, cpu, profile.interfaceMask, checkNotNull(storage))
    }

    internal fun tickMachine() {
        if (!powerEnabled) return
        val cpu = CpuPower.forFuel(checkNotNull(hardware).nominalFuel)
        if (!energy.consume(cpu.idle)) return powerLost()
        // Energy has no comparator output. Mark the chunk dirty without notifying neighbours.
        level?.blockEntityChanged(blockPos)
        tickComputer()
        val state = runtimeState
        if (state !is ProgramComputerState.PoweredOff) {
            started = state != ProgramComputerState.Closed
            return
        }
        if (state.reason == ProgramComputerStopReason.NeverStarted) return
        val stopped = state.reason as? ProgramComputerStopReason.Failure
        if (stopped != null) {
            val cause = (stopped.failure as? ProgramComputerFailure.Runtime)?.failure
            val notice =
                when (cause) {
                    is ProgramFailure.Allocation -> {
                        BootNotice.OUT_OF_MEMORY
                    }

                    is ProgramFailure.UncaughtException, is ProgramFailure.Trap, is ProgramFailure.Fault -> {
                        BootNotice.CRASHED
                    }

                    else -> {
                        when {
                            started -> BootNotice.CRASHED
                            storage?.install == true -> BootNotice.INSTALL_FAILED
                            else -> BootNotice.START_FAILED
                        }
                    }
                }
            failure = notice
            operatorId?.let { level?.getPlayerByUUID(it) }?.let {
                assemblyMessage(it, Component.translatable("assembly.$MOD.${notice.key}"))
            }
        }
        setPower(false)
    }

    internal fun retire() {
        if (powered) setPower(false)
        retireComputer()
    }

    fun togglePower(
        player: Player,
        install: Boolean = false,
    ): Boolean {
        val world = level ?: return false
        if (world.isClientSide || isRemoved) return false
        if (install && powered) return false
        if (!powered) {
            model.missing(chassis)?.let {
                assemblyMessage(player, Component.translatable("assembly.$MOD.$it"))
                return false
            }
            if (bootNotice == BootNotice.COOLING) {
                assemblyMessage(player, Component.translatable("assembly.$MOD.cooling"))
                return false
            }
            if (!readyToStart) {
                assemblyMessage(player, Component.translatable("assembly.$MOD.no_power"))
                return false
            }
            val media = drives(initialize = true)
            if (media == null) {
                assemblyMessage(player, Component.translatable("assembly.$MOD.invalid_disk"))
                return false
            }
            storage = BootStorage(media, resume = false, install = install)
            savedConfiguration = configuration(media)
            operatorId = player.uuid
        }
        setPower(!powered)
        return true
    }

    private fun setPower(
        on: Boolean,
        tripped: Boolean = false,
    ) {
        assemblyRevision++
        started = false
        if (on) failure = null
        hardware = if (on) requireNotNull(model.capture(chassis)) else null
        powered = on
        switchPower(on)
        if (!on) {
            storage = null
            savedConfiguration = null
            operatorId = null
        }
        overheated = tripped && model != Chassis.NETTOP
        testUntil = 0L
        signals = PanelSignals()
        setChanged()
        syncPanel()
        scheduleHeat()
    }

    fun testLights(): Boolean {
        val world = level ?: return false
        if (world.isClientSide || !powered || testing) return false
        testUntil = world.gameTime + 200
        syncPanel()
        return true
    }

    override fun ethernetIndicator(
        index: Int,
        value: Int,
    ) {
        val bit = 1 shl index
        val links = if (value == 0) signals.links and bit.inv() else signals.links or bit
        val traffic = if (value == 2) signals.traffic or bit else signals.traffic and bit.inv()
        setActivity(signals.storage, links, traffic)
    }

    // Device events can update these levels without changing any block states.
    fun setActivity(
        storage: Boolean,
        links: Int,
        traffic: Int,
    ) {
        if (!powered || level?.isClientSide != false) return
        val installed = hardware ?: return
        val connected = links and installed.ethernet.keys.fold(0) { mask, index -> mask or (1 shl index) }
        val next = PanelSignals(storage, connected, traffic and connected)
        if (signals == next) return
        signals = next
        syncPanel()
    }

    private fun syncPanel() {
        level?.sendBlockUpdated(blockPos, blockState, blockState, Block.UPDATE_CLIENTS)
    }

    override fun getUpdatePacket() = ClientboundBlockEntityDataPacket.create(this)

    override fun getUpdateTag(registries: HolderLookup.Provider) =
        CompoundTag().apply {
            putBoolean("Powered", powered)
            putInt("CpuCelsius", celsius)
            putInt("CpuPercent", cpuPercent)
            putBoolean("Overheated", overheated)
            putInt("Signals", signals.bits)
            putLong("TestUntil", testUntil)
        }

    private fun componentsChanged() {
        assemblyRevision++
        failure = null
        if (powered && level?.isClientSide == false && (model.capture(chassis) != hardware || drives() != storage?.drives)) {
            setPower(false)
        }
        updatePanel()
        setChanged()
    }

    override fun onLoad() {
        super.onLoad()
        updatePanel(reloading = true)
        scheduleHeat()
    }

    private fun detachMissingPorts(world: ServerLevel) {
        val book = EthernetStorage.get(world)
        for (index in EthernetJack.COMPUTER_SOCKETS) {
            if (ethernetCentre(index) == null) book.detach(EthernetJack(blockPos.asLong(), index, false))
        }
    }

    private fun updatePanel(reloading: Boolean = false) {
        val world = level ?: return
        if (world !is ServerLevel || isRemoved || world.getBlockState(blockPos) != blockState) return
        val valid = model.validBays(chassis)

        fun plate(
            col: Int,
            row: Int,
        ) = if (!valid) Faceplate.BLANK else Faceplate.of(model.stack(chassis, Socket(Kind.BAY, col, row)))
        val twoRows = blockState.block is DesktopBlock
        val bottom = if (twoRows) 1 else 0
        var next =
            blockState
                .setValue(AssemblyBlock.LEFT, plate(0, bottom))
                .setValue(AssemblyBlock.RIGHT, plate(1, bottom))
        if (twoRows) {
            next =
                next
                    .setValue(DesktopBlock.TOP_LEFT, plate(0, 0))
                    .setValue(DesktopBlock.TOP_RIGHT, plate(1, 0))
        }
        if (next != blockState) {
            world.setBlock(blockPos, next, Block.UPDATE_CLIENTS)
        } else if (!reloading) {
            return
        }
        // Saved block state can already match the items while a stale cable remains in world data.
        detachMissingPorts(world)
    }

    override fun getDisplayName(): Component = model.block.name

    override fun createMenu(
        id: Int,
        inventory: Inventory,
        player: Player,
    ) = AssemblyMenu(id, inventory, model, this)

    protected fun restore(
        temperature: Int,
        percent: Int,
        tripped: Boolean,
        running: Boolean,
        expected: String,
    ) {
        heat.restore(if (model == Chassis.NETTOP) CpuHeat.AMBIENT else temperature, percent)
        overheated = tripped && model != Chassis.NETTOP
        hardware = if (running && !overheated && celsius < CpuHeat.SHUTDOWN) model.capture(chassis) else null
        val media = if (hardware != null) drives()?.takeIf { configuration(it) == expected } else null
        if (media == null) hardware = null
        storage = media?.let { BootStorage(it, resume = true, install = false) }
        savedConfiguration = expected.takeIf { media != null }
        powered = hardware != null
        if (!powered) switchPower(false)
        signals = PanelSignals()
        testUntil = 0L
    }

    protected fun restorePanel(
        temperature: Int,
        percent: Int,
        tripped: Boolean,
        running: Boolean,
        lights: Int,
        until: Long,
    ) {
        heat.restore(if (model == Chassis.NETTOP) CpuHeat.AMBIENT else temperature, percent)
        overheated = tripped && model != Chassis.NETTOP
        powered = running
        signals = PanelSignals.fromBits(lights)
        testUntil = until
    }
}
