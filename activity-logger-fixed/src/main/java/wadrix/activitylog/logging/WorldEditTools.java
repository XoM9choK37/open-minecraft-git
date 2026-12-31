package wadrix.activitylog.logging;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

public final class WorldEditTools {
    private static final boolean AVAILABLE = classPresent("com.sk89q.worldedit.neoforge.NeoForgeWorldEdit");

    private WorldEditTools() {}

    public static boolean hasBrush(ServerPlayer player) {
        Object tool = boundTool(player);
        if (tool == null) {
            return false;
        }
        try {
            Class<?> brushTool = Class.forName("com.sk89q.worldedit.command.tool.BrushTool");
            return brushTool.isInstance(tool);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean hasBoundTool(ServerPlayer player) {
        return boundTool(player) != null;
    }

    private static Object boundTool(ServerPlayer player) {
        if (!AVAILABLE || player == null) {
            return null;
        }
        ItemStack held = player.getMainHandItem();
        if (held.isEmpty()) {
            return null;
        }
        try {
            Class<?> modClass = Class.forName("com.sk89q.worldedit.neoforge.NeoForgeWorldEdit");
            Object inst = modClass.getField("inst").get(null);
            if (inst == null) {
                return null;
            }
            Object session = modClass.getMethod("getSession", ServerPlayer.class).invoke(inst, player);
            if (session == null) {
                return null;
            }
            Object toolControl = session.getClass().getMethod("isToolControlEnabled").invoke(session);
            if (toolControl instanceof Boolean enabled && !enabled) {
                return null;
            }
            Class<?> adapter = Class.forName("com.sk89q.worldedit.neoforge.NeoForgeAdapter");
            Object itemType = adapter.getMethod("adapt", Item.class).invoke(null, held.getItem());
            Class<?> itemTypeClass = Class.forName("com.sk89q.worldedit.world.item.ItemType");
            return session.getClass().getMethod("getTool", itemTypeClass).invoke(session, itemType);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean classPresent(String name) {
        try {
            Class.forName(name);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
