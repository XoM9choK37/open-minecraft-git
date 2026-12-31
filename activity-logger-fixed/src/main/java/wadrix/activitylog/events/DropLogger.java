/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  net.minecraft.server.level.ServerPlayer
 *  net.minecraft.world.entity.player.Player
 *  net.minecraft.world.item.ItemStack
 *  net.neoforged.bus.api.SubscribeEvent
 *  net.neoforged.neoforge.event.entity.item.ItemTossEvent
 */
package wadrix.activitylog.events;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.item.ItemTossEvent;
import wadrix.activitylog.logging.LogManager;
import wadrix.activitylog.logging.LogTypes;

public class DropLogger {
    @SubscribeEvent
    public void onDrop(ItemTossEvent event) {
        Player player = event.getPlayer();
        if (!(player instanceof ServerPlayer)) {
            return;
        }
        ServerPlayer player2 = (ServerPlayer)player;
        ItemStack stack = event.getEntity().getItem();
        String item = stack.getItem().builtInRegistryHolder().key().location().toString();
        int count = stack.getCount();
        String pos = player2.blockPosition().toShortString();
        String msg = "DROPPED " + item + " x" + count + " at " + pos;
        LogManager.log(player2, LogTypes.DROPS, msg);
    }
}

