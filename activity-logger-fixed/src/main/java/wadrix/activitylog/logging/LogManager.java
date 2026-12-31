package wadrix.activitylog.logging;

import java.io.File;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

public class LogManager {
    private static final java.util.concurrent.atomic.AtomicLong SEQUENCE = new java.util.concurrent.atomic.AtomicLong();

    public static void resetSequence() {
        SEQUENCE.set(0L);
    }

    public static void log(ServerPlayer player, LogTypes type, String message) {
        if (player == null || player.getServer() == null) {
            return;
        }
        enqueue(worldDir(player.getServer()), player.getUUID(), type, message);
    }

    public static void logServer(MinecraftServer server, String message, LogTypes type) {
        if (server == null) {
            return;
        }
        enqueue(worldDir(server), null, type, message);
    }

    public static File worldDir(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).toFile();
    }

    private static void enqueue(File worldDir, java.util.UUID uuid, LogTypes type, String message) {
        if (worldDir == null || message == null) {
            return;
        }
        LogQueue.QUEUE.add(new LogEntry(worldDir, TimeUtil.now(), SEQUENCE.incrementAndGet(), uuid, type, message));
    }
}
