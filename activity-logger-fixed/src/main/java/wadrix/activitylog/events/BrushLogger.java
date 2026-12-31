package wadrix.activitylog.events;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import wadrix.activitylog.logging.CommandAudit;
import wadrix.activitylog.logging.LogManager;
import wadrix.activitylog.logging.LogTypes;
import wadrix.activitylog.logging.SelectionTracker;
import wadrix.activitylog.logging.WorldEditTools;

public class BrushLogger {
    private static final Map<UUID, String> LAST_CLICK = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> LAST_CLICK_AT = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> STARTED = ThreadLocal.withInitial(() -> Boolean.FALSE);

    public static void clear() {
        LAST_CLICK.clear();
        LAST_CLICK_AT.clear();
        STARTED.remove();
        CommandAudit.flushInteract();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void beginRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        begin(event.getEntity(), event.getHand(), event.getPos(), "right");
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void endRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        end();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void beginRightClickItem(PlayerInteractEvent.RightClickItem event) {
        Player player = event.getEntity();
        BlockPos target = player instanceof ServerPlayer serverPlayer
            ? SelectionTracker.lookedBlock(serverPlayer)
            : null;
        begin(player, event.getHand(), target, "right");
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void endRightClickItem(PlayerInteractEvent.RightClickItem event) {
        end();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void beginLeftClickBlock(PlayerInteractEvent.LeftClickBlock event) {
        begin(event.getEntity(), event.getHand(), event.getPos(), "left");
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void endLeftClickBlock(PlayerInteractEvent.LeftClickBlock event) {
        end();
    }

    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post event) {
        end();
        CommandAudit.flushInteract();
    }

    private static void begin(Player player, InteractionHand hand, BlockPos target, String click) {
        if (!(player instanceof ServerPlayer serverPlayer) || hand != InteractionHand.MAIN_HAND) {
            return;
        }
        if (serverPlayer.level().isClientSide() || !WorldEditTools.hasBrush(serverPlayer)) {
            return;
        }
        BlockPos hit = target != null ? target : serverPlayer.blockPosition();
        String key = click + " " + SelectionTracker.shortPos(hit);
        long now = System.currentTimeMillis();
        UUID id = serverPlayer.getUUID();
        Long previousAt = LAST_CLICK_AT.get(id);
        if (key.equals(LAST_CLICK.get(id)) && previousAt != null && now - previousAt < 50) {
            return;
        }
        if (!CommandAudit.beginInteract(serverPlayer)) {
            return;
        }
        LAST_CLICK.put(id, key);
        LAST_CLICK_AT.put(id, now);
        STARTED.set(Boolean.TRUE);
        ItemStack held = serverPlayer.getMainHandItem();
        String item = BuiltInRegistries.ITEM.getKey(held.getItem()).toString();
        String message = "BRUSH " + click + " " + item
            + " at " + SelectionTracker.shortPos(hit)
            + " | at " + SelectionTracker.shortPos(serverPlayer.blockPosition())
            + " | dir " + SelectionTracker.facing(serverPlayer);
        LogManager.log(serverPlayer, LogTypes.COMMANDS, message);
    }

    private static void end() {
        if (!Boolean.TRUE.equals(STARTED.get())) {
            return;
        }
        STARTED.set(Boolean.FALSE);
        CommandAudit.endInteract();
    }
}
