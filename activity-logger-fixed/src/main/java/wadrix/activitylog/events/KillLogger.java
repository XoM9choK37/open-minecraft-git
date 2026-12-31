/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  net.minecraft.server.level.ServerPlayer
 *  net.minecraft.world.entity.Entity
 *  net.minecraft.world.entity.LivingEntity
 *  net.neoforged.bus.api.SubscribeEvent
 *  net.neoforged.neoforge.event.entity.living.LivingDeathEvent
 */
package wadrix.activitylog.events;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import wadrix.activitylog.logging.LogManager;
import wadrix.activitylog.logging.LogTypes;

public class KillLogger {
    @SubscribeEvent
    public void onPlayerKill(LivingDeathEvent event) {
        String message;
        Entity entity = event.getSource().getEntity();
        if (!(entity instanceof ServerPlayer)) {
            return;
        }
        ServerPlayer player = (ServerPlayer)entity;
        LivingEntity killedEntity = event.getEntity();
        String entityName = killedEntity.getName().toString();
        if (killedEntity instanceof ServerPlayer) {
            ServerPlayer victim = (ServerPlayer)killedEntity;
            message = "KILLED PLAYER: " + victim.getName().getString();
        } else {
            message = "KILLED " + entityName;
        }
        LogManager.log(player, LogTypes.KILLS, message);
    }
}

