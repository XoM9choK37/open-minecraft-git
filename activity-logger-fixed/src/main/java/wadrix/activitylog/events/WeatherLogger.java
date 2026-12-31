package wadrix.activitylog.events;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import wadrix.activitylog.logging.LogManager;
import wadrix.activitylog.logging.LogTypes;

public class WeatherLogger {
    private final Map<ResourceKey<Level>, Boolean> lastRainingMap = new HashMap<>();
    private final Map<ResourceKey<Level>, Boolean> lastThunderingMap = new HashMap<>();

    public void reset() {
        this.lastRainingMap.clear();
        this.lastThunderingMap.clear();
    }

    @SubscribeEvent
    public void onWorldTick(LevelTickEvent.Post event) {
        if (event.getLevel().isClientSide()) {
            return;
        }
        if (!(event.getLevel() instanceof ServerLevel serverLevel)) {
            return;
        }
        ResourceKey<Level> dimensionKey = serverLevel.dimension();
        boolean isRaining = serverLevel.isRaining();
        boolean isThundering = serverLevel.isThundering();
        boolean lastRaining = this.lastRainingMap.getOrDefault(dimensionKey, false);
        boolean lastThundering = this.lastThunderingMap.getOrDefault(dimensionKey, false);
        if (isRaining != lastRaining) {
            String msg = isRaining ? "WEATHER STARTED: Rain" : "WEATHER STOPPED: Rain";
            LogManager.logServer(serverLevel.getServer(), msg, LogTypes.WEATHER);
            this.lastRainingMap.put(dimensionKey, isRaining);
        }
        if (isThundering != lastThundering) {
            String msg = isThundering ? "WEATHER STARTED: Thunder" : "WEATHER STOPPED: Thunder";
            LogManager.logServer(serverLevel.getServer(), msg, LogTypes.WEATHER);
            this.lastThunderingMap.put(dimensionKey, isThundering);
        }
    }
}
