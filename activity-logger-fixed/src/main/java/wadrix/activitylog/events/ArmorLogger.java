/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  net.minecraft.server.level.ServerPlayer
 *  net.minecraft.world.entity.EquipmentSlot
 *  net.minecraft.world.entity.LivingEntity
 *  net.minecraft.world.item.ItemStack
 *  net.neoforged.bus.api.SubscribeEvent
 *  net.neoforged.neoforge.event.entity.living.LivingEquipmentChangeEvent
 */
package wadrix.activitylog.events;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.living.LivingEquipmentChangeEvent;
import wadrix.activitylog.logging.LogManager;
import wadrix.activitylog.logging.LogTypes;

public class ArmorLogger {
    @SubscribeEvent
    public void onEquipmentChange(LivingEquipmentChangeEvent event) {
        String msg;
        String itemId;
        LivingEntity livingEntity = event.getEntity();
        if (!(livingEntity instanceof ServerPlayer)) {
            return;
        }
        ServerPlayer player = (ServerPlayer)livingEntity;
        EquipmentSlot slot = event.getSlot();
        ItemStack from = event.getFrom();
        ItemStack to = event.getTo();
        String slotName = slot.getName();
        if (!from.isEmpty() && to.isEmpty()) {
            itemId = from.getItem().builtInRegistryHolder().key().location().toString();
            msg = "UNEQUIPPED " + slotName.toUpperCase() + ": " + itemId;
            LogManager.log(player, LogTypes.ARMOR, msg);
        }
        if (from.isEmpty() && !to.isEmpty()) {
            itemId = to.getItem().builtInRegistryHolder().key().location().toString();
            msg = "EQUIPPED " + slotName.toUpperCase() + ": " + itemId;
            LogManager.log(player, LogTypes.ARMOR, msg);
        }
        if (!from.isEmpty() && !to.isEmpty()) {
            String fromId = from.getItem().builtInRegistryHolder().key().location().toString();
            String toId = to.getItem().builtInRegistryHolder().key().location().toString();
            String msg2 = "REPLACED " + slotName.toUpperCase() + ": " + fromId + " -> " + toId;
            LogManager.log(player, LogTypes.ARMOR, msg2);
        }
    }
}

