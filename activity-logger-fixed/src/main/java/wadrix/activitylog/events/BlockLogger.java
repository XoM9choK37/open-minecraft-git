package wadrix.activitylog.events;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.level.BlockEvent;
import wadrix.activitylog.logging.LogManager;
import wadrix.activitylog.logging.LogTypes;
import wadrix.activitylog.util.BlockText;

public class BlockLogger {
    @SubscribeEvent
    public void onBreak(BlockEvent.BreakEvent event) {
        Player player = event.getPlayer();
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return;
        }
        String broken = BlockText.describe(event.getState());
        String message = "BROKE " + broken + " at " + event.getPos().toShortString() + " replaced minecraft:air";
        LogManager.log(serverPlayer, LogTypes.BLOCK_BREAK, message);
    }

    @SubscribeEvent
    public void onPlace(BlockEvent.EntityPlaceEvent event) {
        Entity entity = event.getEntity();
        if (!(entity instanceof ServerPlayer player)) {
            return;
        }
        if (event instanceof BlockEvent.EntityMultiPlaceEvent multiPlace) {
            for (BlockSnapshot snapshot : multiPlace.getReplacedBlockSnapshots()) {
                BlockState placed = player.level().getBlockState(snapshot.getPos());
                logPlaced(player, snapshot.getPos(), placed, snapshot.getState());
            }
            return;
        }
        BlockSnapshot snapshot = event.getBlockSnapshot();
        BlockState placed = event.getPlacedBlock();
        BlockState previous = snapshot != null ? snapshot.getState() : event.getBlockSnapshot().getState();
        logPlaced(player, event.getPos(), placed, previous);
    }

    static void logPlaced(ServerPlayer player, BlockPos pos, BlockState placed, BlockState previous) {
        String message = "PLACED " + BlockText.describe(placed)
            + " at " + pos.toShortString()
            + " replaced " + BlockText.describe(previous);
        LogManager.log(player, LogTypes.BLOCK_PLACE, message);
    }

    public static void logChanged(ServerPlayer player, BlockPos pos, BlockState previous, BlockState next) {
        if (next == null || previous == null || next.equals(previous)) {
            return;
        }
        if (next.isAir()) {
            String message = "BROKE " + BlockText.describe(previous)
                + " at " + pos.toShortString()
                + " replaced " + BlockText.describe(next);
            LogManager.log(player, LogTypes.BLOCK_BREAK, message);
            return;
        }
        logPlaced(player, pos, next, previous);
    }

    public static void logChanged(MinecraftServer server, BlockPos pos, BlockState previous, BlockState next) {
        if (server == null || next == null || previous == null || next.equals(previous)) {
            return;
        }
        if (next.isAir()) {
            String message = "BROKE " + BlockText.describe(previous)
                + " at " + pos.toShortString()
                + " replaced " + BlockText.describe(next);
            LogManager.logServer(server, message, LogTypes.BLOCK_BREAK);
            return;
        }
        String message = "PLACED " + BlockText.describe(next)
            + " at " + pos.toShortString()
            + " replaced " + BlockText.describe(previous);
        LogManager.logServer(server, message, LogTypes.BLOCK_PLACE);
    }
}
