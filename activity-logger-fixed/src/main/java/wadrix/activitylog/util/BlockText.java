package wadrix.activitylog.util;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

public final class BlockText {
    private BlockText() {}

    public static String describe(BlockState state) {
        if (state == null) {
            return "minecraft:air";
        }
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        if (state.getProperties().isEmpty()) {
            return id;
        }
        StringBuilder builder = new StringBuilder(id);
        builder.append('[');
        boolean first = true;
        for (Property<?> property : state.getProperties()) {
            if (!first) {
                builder.append(',');
            }
            first = false;
            builder.append(property.getName()).append('=').append(valueName(state, property));
        }
        builder.append(']');
        return builder.toString();
    }

    private static <T extends Comparable<T>> String valueName(BlockState state, Property<T> property) {
        return property.getName(state.getValue(property));
    }
}
