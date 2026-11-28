package org.valkyrienskies.eureka.block

import com.mojang.serialization.MapCodec
import com.mojang.serialization.codecs.RecordCodecBuilder
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.context.BlockPlaceContext
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.BaseEntityBlock
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.RenderShape
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.BlockEntityTicker
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.StateDefinition
import net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING
import net.minecraft.world.level.pathfinder.PathComputationType
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.shapes.VoxelShape
import org.valkyrienskies.core.api.attachment.getAttachment
import org.valkyrienskies.eureka.blockentity.ShipHelmBlockEntity
import org.valkyrienskies.eureka.ship.EurekaShipControl
import org.valkyrienskies.eureka.util.DirectionalShape
import org.valkyrienskies.eureka.util.RotShapes
import org.valkyrienskies.mod.common.ValkyrienSkiesMod
import org.valkyrienskies.mod.common.getLoadedShipManagingPos
import org.valkyrienskies.mod.common.getShipObjectManagingPos

class ShipHelmBlock(properties: Properties, val woodType: IWoodType) : BaseEntityBlock(properties) {
    val HELM_BASE = RotShapes.box(2.0, 0.0, 2.0, 14.0, 2.0, 14.0)
    val HELM_POLE = RotShapes.box(4.0, 2.0, 5.0, 12.0, 13.0, 13.0)

    val HELM_SHAPE = DirectionalShape(RotShapes.or(HELM_BASE, HELM_POLE))

    // Whole block, so aiming anywhere on the wheel reliably hits the helm (the visual model is
    // inset by 1px, which made edge clicks land on the neighbouring plank).
    val HELM_PICK_SHAPE: VoxelShape = net.minecraft.world.phys.shapes.Shapes.block()

    init {
        registerDefaultState(this.stateDefinition.any().setValue(HORIZONTAL_FACING, Direction.NORTH))
    }

    override fun onPlace(state: BlockState, level: Level, pos: BlockPos, oldState: BlockState, isMoving: Boolean) {
        super.onPlace(state, level, pos, oldState, isMoving)

        if (level.isClientSide) return
        level as ServerLevel

        val ship = level.getShipObjectManagingPos(pos) ?: level.getLoadedShipManagingPos(pos) ?: return
        EurekaShipControl.getOrCreate(ship).helms += 1
    }

    override fun onRemove(state: BlockState, level: Level, pos: BlockPos, newState: BlockState, isMoving: Boolean) {
        super.onRemove(state, level, pos, newState, isMoving)

        if (level.isClientSide) return
        level as ServerLevel

        level.getLoadedShipManagingPos(pos)?.getAttachment<EurekaShipControl>()?.let { control ->

            if (control.helms <= 1 && control.seatedPlayer?.vehicle?.type == ValkyrienSkiesMod.SHIP_MOUNTING_ENTITY_TYPE) {
                control.seatedPlayer!!.unRide()
                control.seatedPlayer = null
            }

            control.helms -= 1
        }
    }

    override fun useWithoutItem(
        state: BlockState,
        level: Level,
        pos: BlockPos,
        player: Player,
        blockHitResult: BlockHitResult
    ): InteractionResult {
        if (level.isClientSide) return InteractionResult.SUCCESS
        val blockEntity = level.getBlockEntity(pos) as ShipHelmBlockEntity

        val helmUseLogger = org.slf4j.LoggerFactory.getLogger("EurekaHelmUse")
        val shipAtPos = level.getLoadedShipManagingPos(pos) != null
        helmUseLogger.info(
            "[Eureka helm use] player={} secondaryUse={} shift={} shipAtPos={} vehicle={} alive={} pos={} hitPos={} hitLoc={} eye={}",
            player.name.string, player.isSecondaryUseActive, player.isShiftKeyDown, shipAtPos,
            player.vehicle?.type, player.vehicle?.isAlive,
            pos.toShortString(), blockHitResult.blockPos.toShortString(),
            blockHitResult.location.toString(),
            "(${player.x}, ${player.y}, ${player.z})"
        )

        // PORT(1.21.4): while the player is already at this wheel, a plain right click opens the
        // helm panel instead of re-seating them. Upstream only exposed it on sneak+right click,
        // but sneak is also the dismount key here, so a driver could never reach the panel without
        // first dropping off the wheel.
        val alreadyAtWheel = player.vehicle is org.valkyrienskies.mod.common.entity.ShipMountingEntity

        val result = if (player.isSecondaryUseActive || alreadyAtWheel) {
            player.openMenu(blockEntity)
            InteractionResult.CONSUME
        } else if (level.getLoadedShipManagingPos(pos) == null) {
            player.displayClientMessage(Component.translatable("info.vs_eureka.sneak_to_open_helm"), true)
            InteractionResult.CONSUME
        } else if (blockEntity.sit(player)) {
            InteractionResult.CONSUME
        } else {
            InteractionResult.PASS
        }
        helmUseLogger.info("[Eureka helm use] -> result={} vehicleNow={}", result, player.vehicle?.type)
        return result
    }

    override fun getRenderShape(blockState: BlockState): RenderShape {
        return RenderShape.MODEL
    }

    override fun getStateForPlacement(ctx: BlockPlaceContext): BlockState? {
        return defaultBlockState()
            .setValue(HORIZONTAL_FACING, ctx.horizontalDirection.opposite)
    }

    override fun createBlockStateDefinition(builder: StateDefinition.Builder<Block, BlockState>) {
        builder.add(HORIZONTAL_FACING)
    }

    override fun newBlockEntity(blockPos: BlockPos, state: BlockState): BlockEntity {
        return ShipHelmBlockEntity(blockPos, state)
    }

    // PORT(1.21.4): the pick shape is the whole block so that aiming anywhere on the wheel
    // reliably hits the helm. It must NOT be used for occlusion though - see getOcclusionShape.
    override fun getShape(
        blockState: BlockState,
        blockGetter: BlockGetter,
        blockPos: BlockPos,
        collisionContext: CollisionContext
    ): VoxelShape {
        return HELM_PICK_SHAPE
    }

    // A full-block shape must not occlude: occlusion is what culls the neighbouring faces, so a
    // whole-block occlusion shape makes the plank next to / under the helm render invisible.
    // The real model is inset (2px base, 8px pole), so reporting an empty occlusion shape is also
    // the truer description of the block.
    public override fun getOcclusionShape(state: BlockState): VoxelShape {
        return net.minecraft.world.phys.shapes.Shapes.empty()
    }

    override fun getCollisionShape(
        blockState: BlockState,
        blockGetter: BlockGetter,
        blockPos: BlockPos,
        collisionContext: CollisionContext
    ): VoxelShape {
        return HELM_SHAPE[blockState.getValue(HORIZONTAL_FACING)]
    }

    override fun useShapeForLightOcclusion(blockState: BlockState): Boolean {
        return false
    }

    override fun isPathfindable(blockState: BlockState, pathComputationType: PathComputationType): Boolean {
        return false
    }

    override fun rotate(state: BlockState, rotation: Rotation): BlockState? {
        return state.setValue(HORIZONTAL_FACING, rotation.rotate(state.getValue(HORIZONTAL_FACING) as Direction)) as BlockState
    }

    override fun <T : BlockEntity?> getTicker(
        level: Level,
        state: BlockState,
        type: BlockEntityType<T>
    ): BlockEntityTicker<T> = BlockEntityTicker { level, pos, state, blockEntity ->
        if (level.isClientSide) return@BlockEntityTicker
        if (blockEntity is ShipHelmBlockEntity) {
            blockEntity.tick()
        }
    }

    override fun codec() = CODEC

    companion object {
        val CODEC: MapCodec<ShipHelmBlock> = RecordCodecBuilder.mapCodec { instance ->
            instance.group(
                propertiesCodec(),
                WoodType.CODEC.fieldOf("wood_type").forGetter { it.woodType as WoodType }
            ).apply(instance, ::ShipHelmBlock)
        }
    }
}
