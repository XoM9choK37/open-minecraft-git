/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  net.minecraft.server.level.ServerPlayer
 *  net.minecraft.world.entity.player.Player
 *  net.minecraft.world.level.block.Block
 *  net.neoforged.bus.api.SubscribeEvent
 *  net.neoforged.neoforge.event.entity.player.PlayerInteractEvent$RightClickBlock
 */
package wadrix.activitylog.events;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import wadrix.activitylog.logging.LogManager;
import wadrix.activitylog.logging.LogTypes;

public class InteractionLogger {
    @SubscribeEvent
    public void onBlockInteract(PlayerInteractEvent.RightClickBlock event) {
        Player player = event.getEntity();
        if (!(player instanceof ServerPlayer)) {
            return;
        }
        ServerPlayer player2 = (ServerPlayer)player;
        Block block = event.getLevel().getBlockState(event.getPos()).getBlock();
        String blockId = block.builtInRegistryHolder().key().location().toString();
        String message = "INTERACTED with " + blockId + " at " + event.getPos().toShortString();
        LogManager.log(player2, LogTypes.INTERACTION, message);
    }
}

