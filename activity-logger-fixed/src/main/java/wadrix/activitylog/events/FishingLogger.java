/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  net.minecraft.server.level.ServerPlayer
 *  net.minecraft.world.entity.player.Player
 *  net.minecraft.world.item.ItemStack
 *  net.neoforged.bus.api.SubscribeEvent
 *  net.neoforged.neoforge.event.entity.player.ItemFishedEvent
 */
package wadrix.activitylog.events;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.ItemFishedEvent;
import wadrix.activitylog.logging.LogManager;
import wadrix.activitylog.logging.LogTypes;

public class FishingLogger {
    @SubscribeEvent
    public void onFish(ItemFishedEvent event) {
        Player player = event.getEntity();
        if (!(player instanceof ServerPlayer)) {
            return;
        }
        ServerPlayer player2 = (ServerPlayer)player;
        if (event.getDrops().isEmpty()) {
            return;
        }
        for (ItemStack stack : event.getDrops()) {
            String item = stack.getItem().builtInRegistryHolder().key().location().toString();
            int count = stack.getCount();
            String msg = "FISHED " + item + " x" + count;
            LogManager.log(player2, LogTypes.FISHING, msg);
        }
    }
}

