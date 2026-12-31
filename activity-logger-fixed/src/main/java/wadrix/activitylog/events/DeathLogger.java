/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  net.minecraft.server.level.ServerPlayer
 *  net.minecraft.world.damagesource.DamageSource
 *  net.minecraft.world.entity.LivingEntity
 *  net.neoforged.bus.api.SubscribeEvent
 *  net.neoforged.neoforge.event.entity.living.LivingDeathEvent
 */
package wadrix.activitylog.events;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import wadrix.activitylog.logging.LogManager;
import wadrix.activitylog.logging.LogTypes;

public class DeathLogger {
    @SubscribeEvent
    public void onPlayerDeath(LivingDeathEvent event) {
        LivingEntity livingEntity = event.getEntity();
        if (!(livingEntity instanceof ServerPlayer)) {
            return;
        }
        ServerPlayer player = (ServerPlayer)livingEntity;
        DamageSource source = event.getSource();
        Object deathMessage = source.getMsgId();
        if (source.getEntity() != null) {
            deathMessage = (String)deathMessage + " by " + source.getEntity().getName().getString();
        }
        String msg = "DIED: " + (String)deathMessage;
        LogManager.log(player, LogTypes.DEATHS, msg);
    }
}

