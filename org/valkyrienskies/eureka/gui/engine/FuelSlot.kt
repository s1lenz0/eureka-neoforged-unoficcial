package org.valkyrienskies.eureka.gui.engine

import net.minecraft.world.Container
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.entity.BlockEntity
import org.valkyrienskies.eureka.registry.FuelRegistry

class FuelSlot(container: Container, slot: Int, x: Int, y: Int) : Slot(container, slot, x, y) {
    override fun mayPlace(stack: ItemStack): Boolean {
        // The container is the engine block entity, so its level supplies the FuelValues table.
        val level = (container as? BlockEntity)?.level
        return FuelRegistry.INSTANCE.get(stack, level) > 0 || isBucket(stack)
    }

    override fun getMaxStackSize(stack: ItemStack): Int {
        return if (isBucket(stack)) 1 else super.getMaxStackSize(stack)
    }

    private fun isBucket(stack: ItemStack): Boolean {
        return stack.item === Items.BUCKET
    }
}
