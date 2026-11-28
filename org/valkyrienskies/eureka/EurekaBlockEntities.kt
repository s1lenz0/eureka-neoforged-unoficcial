package org.valkyrienskies.eureka

import net.minecraft.Util
import net.minecraft.core.BlockPos
import net.minecraft.core.Registry
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import net.minecraft.util.datafix.fixes.References
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockState
import java.lang.reflect.Proxy
import org.valkyrienskies.eureka.blockentity.EngineBlockEntity
import org.valkyrienskies.eureka.blockentity.ShipHelmBlockEntity
import org.valkyrienskies.eureka.registry.DeferredRegister
import org.valkyrienskies.eureka.registry.RegistrySupplier

@Suppress("unused")
object EurekaBlockEntities {
    private val BLOCKENTITIES = DeferredRegister.create(EurekaMod.MOD_ID, Registries.BLOCK_ENTITY_TYPE)

    val SHIP_HELM = setOf(
        EurekaBlocks.OAK_SHIP_HELM,
        EurekaBlocks.SPRUCE_SHIP_HELM,
        EurekaBlocks.BIRCH_SHIP_HELM,
        EurekaBlocks.JUNGLE_SHIP_HELM,
        EurekaBlocks.ACACIA_SHIP_HELM,
        EurekaBlocks.DARK_OAK_SHIP_HELM,
        EurekaBlocks.CRIMSON_SHIP_HELM,
        EurekaBlocks.WARPED_SHIP_HELM
    ) withBE ::ShipHelmBlockEntity byName "ship_helm"

    val ENGINE = EurekaBlocks.ENGINE withBE ::EngineBlockEntity byName "engine"

    fun register() {
        BLOCKENTITIES.applyAll()
    }

    private infix fun <T : BlockEntity> Set<RegistrySupplier<out Block>>.withBE(blockEntity: (BlockPos, BlockState) -> T) =
        Pair(this, blockEntity)

    private infix fun <T : BlockEntity> RegistrySupplier<out Block>.withBE(blockEntity: (BlockPos, BlockState) -> T) =
        Pair(setOf(this), blockEntity)

    private infix fun <T : BlockEntity> Block.withBE(blockEntity: (BlockPos, BlockState) -> T) = Pair(this, blockEntity)
    private infix fun <T : BlockEntity> Pair<Set<RegistrySupplier<out Block>>, (BlockPos, BlockState) -> T>.byName(name: String): RegistrySupplier<BlockEntityType<T>> =
        BLOCKENTITIES.register(name) {
            newBlockEntityType(this.second, this.first.map { it.get() }.toTypedArray())
        }

    // 1.21.4 dropped BlockEntityType.Builder and keeps the constructors private in vanilla
    // (NeoForge re-opens them at runtime with its access transformer), so the type is built
    // reflectively once at registration time.
    @Suppress("UNCHECKED_CAST")
    private fun <T : BlockEntity> newBlockEntityType(
        factory: (BlockPos, BlockState) -> T,
        validBlocks: Array<Block>
    ): BlockEntityType<T> {
        val supplierClass = Class.forName("net.minecraft.world.level.block.entity.BlockEntityType\$BlockEntitySupplier")
        val supplier = Proxy.newProxyInstance(supplierClass.classLoader, arrayOf(supplierClass)) { _, _, args ->
            factory(args!![0] as BlockPos, args[1] as BlockState)
        }
        val ctor = BlockEntityType::class.java.declaredConstructors.first {
            it.parameterCount == 2 && it.parameterTypes[1] == Set::class.java
        }
        ctor.isAccessible = true
        return ctor.newInstance(supplier, validBlocks.toSet()) as BlockEntityType<T>
    }
}
