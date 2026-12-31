package wadrix.activitylog.logging;

import java.io.File;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;

public class AsyncLogWorker implements Runnable {
    private volatile boolean running = true;

    public void stop() {
        this.running = false;
    }

    @Override
    public void run() {
        while (this.running || !LogQueue.QUEUE.isEmpty()) {
            LogEntry entry = LogQueue.QUEUE.poll();
            if (entry != null) {
                write(entry);
                continue;
            }
            try {
                Thread.sleep(10L);
            } catch (InterruptedException interrupted) {
                if (!this.running) {
                    break;
                }
            }
        }
        LogEntry leftover;
        while ((leftover = LogQueue.QUEUE.poll()) != null) {
            write(leftover);
        }
    }

    static void write(LogEntry entry) {
        if (entry == null || entry.worldDir == null || entry.type == null) {
            return;
        }
        try {
            File folder = entry.playerUUID == null || isServerLog(entry.type)
                ? new File(entry.worldDir, "activity_logs/server")
                : new File(entry.worldDir, "activity_logs/players/" + String.valueOf(entry.playerUUID));
            folder.mkdirs();
            File file = new File(folder, entry.type.file);
            try (FileWriter writer = new FileWriter(file, StandardCharsets.UTF_8, true)) {
                writer.write("[" + entry.timestamp + " #" + entry.sequence + "] " + entry.message + "\n");
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static boolean isServerLog(LogTypes type) {
        return type == LogTypes.JOIN
            || type == LogTypes.LEAVE
            || type == LogTypes.CONSOLE
            || type == LogTypes.WEATHER
            || type == LogTypes.EXPLOSION;
    }
}
