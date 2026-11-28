package org.valkyrienskies.eureka.registry;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

public abstract class FuelRegistry {
    public static FuelRegistry INSTANCE = null;

    /**
     * @param level the level the stack is tested in. 1.21.4 moved fuel values (vanilla and
     *              datapack driven) into {@code Level.fuelValues()}, so the stack alone is not
     *              enough to answer this any more.
     */
    public abstract int get(ItemStack stack, Level level);
}
