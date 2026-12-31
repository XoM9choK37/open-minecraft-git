package omg.mod.track;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

public class LogEvent {
    public LocalDateTime timestamp;
    public Integer seq;
    public String kind;
    public String sourceFile;
    public String raw;
    public String player;
    public Pos pos;
    public String block;
    public String command;
    public final Map<String, Object> extra = new LinkedHashMap<>();
}
