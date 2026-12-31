package wadrix.activitylog.events;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import wadrix.activitylog.logging.LogManager;
import wadrix.activitylog.logging.LogTypes;
import wadrix.activitylog.logging.SelectionTracker;

public class WandLogger {
    private static final Map<UUID, String> LAST_SELECTION = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> LAST_SELECTION_AT = new ConcurrentHashMap<>();

    @SubscribeEvent
    public void onLeftClick(PlayerInteractEvent.LeftClickBlock event) {
        logSelection(event.getEntity(), event.getHand(), event.getPos(), "pos1");
    }

    @SubscribeEvent
    public void onRightClick(PlayerInteractEvent.RightClickBlock event) {
        logSelection(event.getEntity(), event.getHand(), event.getPos(), "pos2");
    }

    private static void logSelection(
        net.minecraft.world.entity.player.Player player,
        InteractionHand hand,
        BlockPos pos,
        String which
    ) {
        if (!(player instanceof ServerPlayer serverPlayer) || pos == null || hand != InteractionHand.MAIN_HAND) {
            return;
        }
        ItemStack held = serverPlayer.getMainHandItem();
        if (!held.is(Items.WOODEN_AXE)) {
            return;
        }
        String key = which + " " + SelectionTracker.shortPos(pos);
        long now = System.currentTimeMillis();
        UUID id = serverPlayer.getUUID();
        Long previousAt = LAST_SELECTION_AT.get(id);
        if (key.equals(LAST_SELECTION.get(id)) && previousAt != null && now - previousAt < 50) {
            return;
        }
        LAST_SELECTION.put(id, key);
        LAST_SELECTION_AT.put(id, now);
        if ("pos1".equals(which)) {
            SelectionTracker.setPos1(serverPlayer, pos);
        } else {
            SelectionTracker.setPos2(serverPlayer, pos);
        }
        String message = "SELECT " + which + " " + SelectionTracker.shortPos(pos)
            + " item minecraft:wooden_axe at " + SelectionTracker.shortPos(serverPlayer.blockPosition());
        LogManager.log(serverPlayer, LogTypes.COMMANDS, message);
    }
}
