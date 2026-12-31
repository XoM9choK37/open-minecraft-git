package wadrix.activitylog.events;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import wadrix.activitylog.logging.LogManager;
import wadrix.activitylog.logging.LogTypes;

public class ExplosionLogger {
    @SubscribeEvent
    public void onExplosion(ExplosionEvent.Detonate event) {
        Level level = event.getLevel();
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }
        Explosion explosion = event.getExplosion();
        Vec3 pos = explosion.center();
        Entity source = explosion.getDirectSourceEntity();
        if (source != null) {
            pos = source.position();
        }
        String posStr = (int) pos.x + " " + (int) pos.y + " " + (int) pos.z;
        String dimension = serverLevel.dimension().location().toString();
        int blocks = event.getAffectedBlocks().size();
        String msg = "EXPLOSION at " + posStr + " dimension=" + dimension + " blocksDestroyed=" + blocks;
        LogManager.logServer(serverLevel.getServer(), msg, LogTypes.EXPLOSION);
    }
}
