/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  net.minecraft.server.level.ServerPlayer
 *  net.minecraft.world.entity.player.Player
 *  net.minecraft.world.item.ItemStack
 *  net.neoforged.bus.api.SubscribeEvent
 *  net.neoforged.neoforge.event.entity.player.TradeWithVillagerEvent
 */
package wadrix.activitylog.events;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.TradeWithVillagerEvent;
import wadrix.activitylog.logging.LogManager;
import wadrix.activitylog.logging.LogTypes;

public class TradeLogger {
    @SubscribeEvent
    public void onTrade(TradeWithVillagerEvent event) {
        Player player = event.getEntity();
        if (!(player instanceof ServerPlayer)) {
            return;
        }
        ServerPlayer player2 = (ServerPlayer)player;
        ItemStack result = event.getMerchantOffer().getResult();
        ItemStack costA = event.getMerchantOffer().getBaseCostA();
        ItemStack costB = event.getMerchantOffer().getCostB();
        String resultItem = result.getItem().builtInRegistryHolder().key().location().toString();
        int resultCount = result.getCount();
        String cost1 = costA.getItem().builtInRegistryHolder().key().location().toString() + " x" + costA.getCount();
        Object cost2 = "";
        if (!costB.isEmpty()) {
            cost2 = " + " + costB.getItem().builtInRegistryHolder().key().location().toString() + " x" + costB.getCount();
        }
        String msg = "TRADE: " + cost1 + (String)cost2 + " -> " + resultItem + " x" + resultCount;
        LogManager.log(player2, LogTypes.TRADES, msg);
    }
}

