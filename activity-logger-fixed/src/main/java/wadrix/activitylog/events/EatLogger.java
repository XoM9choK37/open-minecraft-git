/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  net.minecraft.server.level.ServerPlayer
 *  net.minecraft.world.entity.LivingEntity
 *  net.minecraft.world.item.ItemStack
 *  net.neoforged.bus.api.SubscribeEvent
 *  net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent$Finish
 */
package wadrix.activitylog.events;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent;
import wadrix.activitylog.logging.LogManager;
import wadrix.activitylog.logging.LogTypes;

public class EatLogger {
    @SubscribeEvent
    public void onItemFinish(LivingEntityUseItemEvent.Finish event) {
        LivingEntity livingEntity = event.getEntity();
        if (!(livingEntity instanceof ServerPlayer)) {
            return;
        }
        ServerPlayer player = (ServerPlayer)livingEntity;
        ItemStack stack = event.getItem();
        String itemId = stack.getItem().builtInRegistryHolder().key().location().toString();
        int count = stack.getCount();
        String message = "ATE " + count + "x " + itemId;
        LogManager.log(player, LogTypes.EAT, message);
    }
}

