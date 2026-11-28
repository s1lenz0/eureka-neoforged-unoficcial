package org.valkyrienskies.eureka.blockentity

import net.minecraft.commands.arguments.EntityAnchorArgument
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction.Axis
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.tags.TagKey
import net.minecraft.world.MenuProvider
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.EntitySpawnReason
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.HorizontalDirectionalBlock
import net.minecraft.world.level.block.StairBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING
import net.minecraft.world.level.block.state.properties.Half
import org.joml.Vector3d
import org.joml.Vector3dc
import org.valkyrienskies.core.api.attachment.getAttachment
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaBlockEntities
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.EurekaMod
import org.valkyrienskies.eureka.block.ShipHelmBlock
import org.valkyrienskies.eureka.gui.shiphelm.ShipHelmScreenMenu
import org.valkyrienskies.eureka.ship.EurekaShipControl
import org.valkyrienskies.eureka.util.ShipAssembler
import org.valkyrienskies.mod.common.ValkyrienSkiesMod
import org.valkyrienskies.mod.common.entity.ShipMountingEntity
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import org.valkyrienskies.mod.common.getShipObjectManagingPos
import org.valkyrienskies.mod.common.networking.PacketControlState
import org.valkyrienskies.mod.common.playerWrapper
import org.valkyrienskies.mod.common.util.toDoubles
import org.valkyrienskies.mod.common.util.toJOMLD
import org.valkyrienskies.mod.common.vsCore
import org.valkyrienskies.mod.util.logger

val ASSEMBLE_BLACKLIST: TagKey<Block> =
    TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(EurekaMod.MOD_ID, "assemble_blacklist"))

class ShipHelmBlockEntity(pos: BlockPos, state: BlockState) :
    BlockEntity(EurekaBlockEntities.SHIP_HELM.get(), pos, state), MenuProvider {

    private val ship: LoadedServerShip? get() = (level as ServerLevel).getShipObjectManagingPos(this.blockPos)
    private val control: EurekaShipControl? get() = ship?.getAttachment(EurekaShipControl::class.java)
    private val seats = mutableListOf<ShipMountingEntity>()
    val assembled get() = ship != null
    val aligning get() = control?.aligning ?: false
    private var shouldDisassembleWhenPossible = false

    // VS 2.5: 装配刚完成时拿到的 ServerShip 还没进入世界，附件要等下一 tick 才挂得上
    private var pendingHelmCount = -1

    // Diagnostic (dbg2): 2s throttle for the helm tick census.
    private var vsTickLogMs = 0L

    override fun createMenu(id: Int, playerInventory: Inventory, player: Player): AbstractContainerMenu {
        return ShipHelmScreenMenu(id, playerInventory, this)
    }

    override fun getDisplayName(): Component {
        return Component.translatable("gui.vs_eureka.ship_helm")
    }

    // Needs to get called server-side
    fun spawnSeat(blockPos: BlockPos, state: BlockState, level: ServerLevel): ShipMountingEntity {
        val newPos = blockPos.relative(state.getValue(HorizontalDirectionalBlock.FACING))
        val newState = level.getBlockState(newPos)
        val newShape = newState.getShape(level, newPos)
        val newBlock = newState.block
        var height = 0.5
        if (!newState.isAir) {
            height = if (
                newBlock is StairBlock &&
                (!newState.hasProperty(StairBlock.HALF) || newState.getValue(StairBlock.HALF) == Half.BOTTOM)
            )
                0.5 // Valid StairBlock
            else
                newShape.max(Axis.Y)
        }
        val entity = ValkyrienSkiesMod.SHIP_MOUNTING_ENTITY_TYPE.create(level, EntitySpawnReason.COMMAND)!!.apply {
            val seatEntityPos: Vector3dc = Vector3d(newPos.x + .5, (newPos.y - .5) + height, newPos.z + .5)
            moveTo(seatEntityPos.x(), seatEntityPos.y(), seatEntityPos.z())

            lookAt(
                EntityAnchorArgument.Anchor.EYES,
                position().add(state.getValue(HORIZONTAL_FACING).stepX.toDouble(), state.getValue(HORIZONTAL_FACING).stepY.toDouble(), state.getValue(HORIZONTAL_FACING).stepZ.toDouble())
            )

            isController = true
        }

        level.addFreshEntityWithPassengers(entity)
        return entity
    }

    fun startRiding(player: Player, force: Boolean, blockPos: BlockPos, state: BlockState, level: ServerLevel): Boolean {
        // PORT(1.21.4): keep one seat alive per helm and reuse it.
        // A freshly spawned seat sits at shipyard coordinates, far outside any player's entity
        // tracking range, so the client never receives an add-entity packet for it: the mount
        // stays one-sided (server thinks the player sits, the client never rides) and the ship can
        // no longer be steered. The seat that already exists in the save *is* on the client, because
        // it arrived with the ship's chunk data when the player joined, so reuse it instead.
        var reusable: ShipMountingEntity? = null
        for (i in seats.size - 1 downTo 0) {
            val candidate = seats[i]
            if (!candidate.isAlive) {
                seats.removeAt(i)
            } else if (!candidate.isVehicle) {
                reusable = candidate
            }
        }

        val seat = reusable ?: spawnSeat(blockPos, blockState, level)
        val ride = player.startRiding(seat, force)
        logger.info(
            "[Eureka sit] player={} reused={} ride={} seatAlive={} seatVehicle={} playerVehicle={}",
            player.name.string, reusable != null, ride, seat.isAlive, seat.isVehicle,
            player.vehicle?.javaClass?.simpleName
        )

        if (ride) {
            control?.seatedPlayer = player
            // PORT(1.21.4): the course is taken from the wheel the player sat down at, not from the
            // camera. The seat entity is never synced to the client, so its own facing cannot be
            // trusted here - the block's facing is what the player actually placed and steered.
            control?.helmFacing = state.getValue(HORIZONTAL_FACING)
            logger.info(
                "[Eureka helm] steering facing={} ship={}",
                state.getValue(HORIZONTAL_FACING), level.getLoadedShipManagingPos(blockPos)?.id
            )
            if (reusable == null) seats.add(seat)
            // PORT(1.21.4): tell the client which ship it is steering. The seat entity is never
            // synced to the client (shipyard coordinates), so without this packet the client has no
            // idea it is driving and stops streaming input -- the ship then stays at impulse 0 even
            // though the server reports a valid controller.
            val shipId = level.getLoadedShipManagingPos(blockPos)?.id ?: 0L
            if (shipId != 0L) {
                with(vsCore.simplePacketNetworking) {
                    PacketControlState(shipId, true).sendToClient(player.playerWrapper)
                }
            }
        }

        return ride
    }

    fun tick() {
        val loaded = ship
        if (System.currentTimeMillis() - vsTickLogMs > 2000L) {
            vsTickLogMs = System.currentTimeMillis()
            logger.debug(
                "[Eureka helm] tick pos={} ship={} control={} helms={} pending={} seats={}",
                blockPos.toShortString(), loaded?.id,
                loaded?.getAttachment(EurekaShipControl::class.java)?.let { "yes" } ?: "no",
                loaded?.getAttachment(EurekaShipControl::class.java)?.helms,
                pendingHelmCount, seats.size
            )
        }
        if (loaded != null) {
            // VS 2.5: 装配后方块实体会被重建，assemble() 里暂存的计数会丢，
            // 所以这里做兜底：control 缺失时按本 helm 自建，并带上暂存计数
            var ctrl = loaded.getAttachment(EurekaShipControl::class.java)
            if (ctrl == null) {
                ctrl = EurekaShipControl.getOrCreate(loaded)
                ctrl.helms = if (pendingHelmCount > 0) pendingHelmCount else 1
                logger.debug("EurekaShipControl lazily attached to ship $loaded with ${ctrl.helms} helm(s)")
            } else if (pendingHelmCount > 0) {
                ctrl.helms = pendingHelmCount
                logger.debug("EurekaShipControl helm count set to $pendingHelmCount on ship $loaded")
            }
            pendingHelmCount = -1
            ctrl.ship = loaded

            // PORT(1.21.4): self-heal the control attachment.
            // The seat entity never ticks server-side (its shipyard column stays at FULL status),
            // so the only code that could put the attachment back is this block entity. A dismount
            // request removes it, yet the player can still be physically sitting on the seat; Eureka
            // then reports validPlayer=false with control=null forever, the ship ignores the client's
            // impulses and the client is never granted control again. Whenever somebody is still on a
            // seat of this helm, re-create the attachment and re-grant control.
            val rider = seats.firstOrNull { it.isVehicle }?.passengers?.firstOrNull() as? Player
            if (rider != null && loaded.getAttachment<org.valkyrienskies.mod.api.SeatedControllingPlayer>() == null) {
                val attachment = org.valkyrienskies.mod.api.SeatedControllingPlayer(
                    blockState.getValue(HORIZONTAL_FACING).opposite
                ).also { it.controllerName = rider.name.string }
                loaded.setAttachment(attachment)
                ctrl.seatedPlayer = rider
                with(vsCore.simplePacketNetworking) {
                    PacketControlState(loaded.id, true).sendToClient(rider.playerWrapper)
                }
                logger.info(
                    "[Eureka helm] re-attached controlling player={} ship={} (attachment was missing)",
                    rider.name.string, loaded.id
                )
            }
            // PORT(1.21.4): a driver who was already seated when the world loaded (or before this
            // build) never went through startRiding, so the course facing would stay null and the
            // ship would fall back to the seat's stock facing. This wheel is the one being used.
            if (ctrl.helmFacing == null) {
                ctrl.helmFacing = blockState.getValue(HORIZONTAL_FACING)
            }
        }
        if (shouldDisassembleWhenPossible && ship?.getAttachment<EurekaShipControl>()?.canDisassemble == true) {
            this.disassemble()
        }
    }

    // Needs to get called server-side
    fun assemble(player: Player) {
        val level = level as ServerLevel

        // Check the block state before assembling to avoid creating an empty ship
        val blockState = level.getBlockState(blockPos)
        if (blockState.block !is ShipHelmBlock) return

        var helmCount = 0
        val builtShip = ShipAssembler.collectBlocks(
            level,
            blockPos
        ) {
            val allowed = !it.isAir && !it.`is`(ASSEMBLE_BLACKLIST) &&
            // TODO: Remove blockBlacklist
            !(EurekaConfig.SERVER.blockBlacklist.isNotEmpty() && EurekaConfig.SERVER.blockBlacklist.contains(BuiltInRegistries.BLOCK.getKey(it.block).toString()))
            // This isn't the best way to count helms, but it'll work I promise!
            if (allowed && it.block is ShipHelmBlock) {
                helmCount++
            }
            return@collectBlocks allowed
        }

        if (builtShip == null) {
            player.displayClientMessage(Component.translatable("gui.vs_eureka.too_big", EurekaConfig.SERVER.maxShipBlocks), true)
            logger.warn("Failed to assemble to large of a ship for ${player.name.string}")
        } else {
            // VS 2.5: assembleToShip 交回来的可能是还没包装成 LoadedServerShip 的 ServerShip(ShipData)，
            // 而附件只能挂在已加载船上，所以先从世界反查一次，取不到再退回强转。
            val loadedShip = level.getLoadedShipManagingPos(blockPos) ?: (builtShip as? LoadedServerShip)
            if (loadedShip != null) {
                EurekaShipControl.getOrCreate(loadedShip).helms = helmCount
            } else {
                // 船刚建好还没进世界，交给 tick() 在下一 tick 挂上附件
                pendingHelmCount = helmCount
                logger.info("Deferred EurekaShipControl attach for $builtShip at $blockPos")
            }
        }
    }

    fun disassemble() {
        val ship = ship ?: return
        val level = level ?: return
        val control = control ?: return

        if (!control.canDisassemble) {
            shouldDisassembleWhenPossible = true
            control.disassembling = true
            control.aligning = true
            return
        }

        val inWorld = ship.shipToWorld.transformPosition(this.blockPos.toJOMLD())

        ShipAssembler.unfillShip(
            level as ServerLevel,
            ship,
            this.blockPos,
            BlockPos.containing(inWorld.x, inWorld.y, inWorld.z)
        )
        // ship.die() TODO i think we do need this no? or autodetecting on all air

        shouldDisassembleWhenPossible = false
    }

    fun align() {
        val control = control ?: return
        control.aligning = !control.aligning
    }

    override fun setRemoved() {
        if (level?.isClientSide == false) {
            for (i in seats.indices) {
                seats[i].kill(level as ServerLevel)
            }
            seats.clear()
        }

        super.setRemoved()
    }

    fun sit(player: Player, force: Boolean = false): Boolean {
        // PORT(1.21.4): a plain right-click while already seated used to open the helm menu here.
        // That made "点一下想操控" end up inside the panel instead: while a Screen is open the
        // keyboard no longer reaches the ship, so the ship looks uncontrollable. Opening the menu
        // stays on the documented gesture (sneak + right-click, see ShipHelmBlock.useWithoutItem).
        if (!force && player.vehicle?.type == ValkyrienSkiesMod.SHIP_MOUNTING_ENTITY_TYPE && seats.contains(player.vehicle as ShipMountingEntity)) {
            player.displayClientMessage(Component.translatable("info.vs_eureka.sneak_to_open_helm"), true)
            return true
        }

        // val seat = spawnSeat(blockPos, blockState, level as ServerLevel)
        // control?.seatedPlayer = player
        // return player.startRiding(seat, force)
        return startRiding(player, force, blockPos, blockState, level as ServerLevel)
    }
    private val logger by logger()
}
