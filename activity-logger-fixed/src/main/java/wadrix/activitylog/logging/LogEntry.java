package wadrix.activitylog.logging;

import java.io.File;
import java.util.UUID;

public class LogEntry {
    public final File worldDir;
    public final String timestamp;
    public final long sequence;
    public final UUID playerUUID;
    public final LogTypes type;
    public final String message;

    public LogEntry(File worldDir, String timestamp, long sequence, UUID uuid, LogTypes type, String message) {
        this.worldDir = worldDir;
        this.timestamp = timestamp;
        this.sequence = sequence;
        this.playerUUID = uuid;
        this.type = type;
        this.message = message;
    }
}
