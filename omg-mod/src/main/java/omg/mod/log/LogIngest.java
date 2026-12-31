package omg.mod.log;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import omg.mod.track.LogEvent;
import omg.mod.track.LogParser;

public class LogIngest {
    private static final Set<String> LOG_NAMES = Set.of("block_place.txt", "block_break.txt", "commands.txt", "console.txt");

    public static Collected collect(
        Path logsRoot,
        JsonObject cursors,
        String worldName,
        Path worldPath,
        Path minecraftDir
    ) {
        List<Path> roots = new ArrayList<>();
        roots.add(logsRoot);
        List<SessionAssign.WorldSession> sessions = List.of();
        if (worldName != null && worldPath != null && minecraftDir != null) {
            sessions = SessionAssign.load(minecraftDir);
            if (!sessions.isEmpty()) {
                roots.addAll(siblingRoots(worldPath));
            }
        }
        List<LogEvent> collected = new ArrayList<>();
        for (Path root : roots) {
            for (LogFile file : iterLogFiles(root)) {
                collected.addAll(readNew(file, cursors));
            }
        }
        if (worldName != null && !sessions.isEmpty()) {
            List<SessionAssign.WorldSession> loaded = sessions;
            collected.removeIf(event -> !SessionAssign.belongs(event.timestamp, event.sourceFile, worldName, logsRoot, loaded));
        }
        collected = dedupe(collected);
        collected = dropIncompleteFills(collected);
        collected.sort(LogIngest::compare);
        return new Collected(collected, cursors);
    }

    private static List<Path> siblingRoots(Path worldPath) {
        List<Path> roots = new ArrayList<>();
        Path saves = worldPath.getParent();
        if (saves == null || !"saves".equals(saves.getFileName().toString()) || !Files.isDirectory(saves)) {
            return roots;
        }
        try (var stream = Files.list(saves)) {
            stream.forEach(candidate -> {
                Path logs = candidate.resolve("activity_logs");
                if (!candidate.toAbsolutePath().normalize().equals(worldPath.toAbsolutePath().normalize()) && Files.isDirectory(logs)) {
                    roots.add(logs);
                }
            });
        } catch (IOException ignored) {
        }
        return roots;
    }

    private static List<LogFile> iterLogFiles(Path logsRoot) {
        List<LogFile> files = new ArrayList<>();
        if (logsRoot == null || !Files.isDirectory(logsRoot)) {
            return files;
        }
        for (String name : List.of("block_place.txt", "block_break.txt", "commands.txt", "console.txt")) {
            Path direct = logsRoot.resolve(name);
            if (Files.isRegularFile(direct)) {
                files.add(new LogFile(direct, kindOf(name), null));
            }
        }
        try (var stream = Files.walk(logsRoot)) {
            stream.filter(Files::isRegularFile).forEach(path -> {
                String name = path.getFileName().toString();
                if (!LOG_NAMES.contains(name)) {
                    return;
                }
                String player = null;
                String parent = path.getParent().getFileName().toString();
                if (!Set.of(logsRoot.getFileName().toString(), "players", "samples", "server").contains(parent)) {
                    player = parent;
                }
                LogFile item = new LogFile(path, kindOf(name), player);
                boolean exists = files.stream().anyMatch(file -> file.path.equals(path));
                if (!exists) {
                    files.add(item);
                }
            });
        } catch (IOException ignored) {
        }
        files.sort(Comparator.comparing(file -> file.path.toString()));
        return files;
    }

    private static List<LogEvent> readNew(LogFile file, JsonObject cursors) {
        List<LogEvent> events = new ArrayList<>();
        Path path = file.path;
        if (!Files.isRegularFile(path)) {
            return events;
        }
        String key = cursorKey(path, cursors);
        long offset = cursors.has(key) ? cursors.get(key).getAsLong() : 0L;
        try {
            byte[] bytes = Files.readAllBytes(path);
            if (bytes.length < offset) {
                offset = 0L;
            }
            int start = (int) offset;
            int consumed = start;
            int lineStart = start;
            for (int i = start; i < bytes.length; i++) {
                if (bytes[i] != '\n') {
                    continue;
                }
                String line = new String(bytes, lineStart, i - lineStart, StandardCharsets.UTF_8);
                if (line.endsWith("\r")) {
                    line = line.substring(0, line.length() - 1);
                }
                LogEvent event = LogParser.parse(file.kind, line, key, file.player);
                if (event != null) {
                    events.add(event);
                }
                consumed = i + 1;
                lineStart = consumed;
            }
            if (lineStart < bytes.length) {
                // Incomplete last line stays unread, matching the Python watcher.
            }
            cursors.addProperty(key, consumed);
        } catch (IOException ignored) {
        }
        return events;
    }

    private static String cursorKey(Path path, JsonObject cursors) {
        String normalized = path.toAbsolutePath().normalize().toString();
        String absolute = path.toAbsolutePath().toString();
        String resolved;
        try {
            resolved = path.toRealPath().toString();
        } catch (IOException error) {
            resolved = normalized;
        }
        if (cursors.has(resolved)) {
            return resolved;
        }
        if (cursors.has(normalized)) {
            return normalized;
        }
        if (cursors.has(absolute)) {
            return absolute;
        }
        return resolved;
    }

    private static List<LogEvent> dedupe(List<LogEvent> events) {
        Set<String> seen = new LinkedHashSet<>();
        List<LogEvent> unique = new ArrayList<>();
        for (LogEvent event : events) {
            String key = event.timestamp + "|" + event.kind + "|"
                + (event.pos == null ? "" : event.pos.key()) + "|"
                + (event.block == null ? "" : event.block) + "|"
                + LogParser.normalizeCommand(event.command == null ? "" : event.command);
            if (seen.add(key)) {
                unique.add(event);
            }
        }
        return unique;
    }

    private static List<LogEvent> dropIncompleteFills(List<LogEvent> events) {
        List<LogEvent> complete = events.stream().filter(event -> "fill".equals(event.kind)).toList();
        List<LogEvent> kept = new ArrayList<>();
        for (LogEvent event : events) {
            if ("unsupported".equals(event.kind) && event.command != null && event.command.toLowerCase().startsWith("fill")) {
                boolean superseded = complete.stream().anyMatch(filled -> {
                    Duration delta = Duration.between(event.timestamp, filled.timestamp);
                    return !delta.isNegative() && delta.getSeconds() <= 30;
                });
                if (superseded) {
                    continue;
                }
            }
            kept.add(event);
        }
        return kept;
    }

    private static int compare(LogEvent left, LogEvent right) {
        int time = left.timestamp.compareTo(right.timestamp);
        if (time != 0) {
            return time;
        }
        boolean leftSeq = left.seq != null;
        boolean rightSeq = right.seq != null;
        if (leftSeq != rightSeq) {
            return leftSeq ? -1 : 1;
        }
        if (leftSeq) {
            int seq = Integer.compare(left.seq, right.seq);
            if (seq != 0) {
                return seq;
            }
        } else {
            int kind = Integer.compare(LogParser.kindOrder(left.kind), LogParser.kindOrder(right.kind));
            if (kind != 0) {
                return kind;
            }
        }
        int source = left.sourceFile.compareTo(right.sourceFile);
        return source != 0 ? source : left.raw.compareTo(right.raw);
    }

    private static String kindOf(String name) {
        if ("block_place.txt".equals(name)) {
            return "place";
        }
        if ("block_break.txt".equals(name)) {
            return "break";
        }
        return "command";
    }

    public record Collected(List<LogEvent> events, JsonObject cursors) {}

    private record LogFile(Path path, String kind, String player) {}
}
