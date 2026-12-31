package omg.mod.log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

public final class SessionAssign {
    private static final Pattern STAMP = Pattern.compile("^\\[(?<stamp>[^\\]]+)\\]");
    private static final Pattern LEVEL = Pattern.compile("ServerLevel\\[(?<world>.+?)\\]");
    private static final Pattern TIME = Pattern.compile("(?<time>\\d{2}:\\d{2}:\\d{2})");
    private static final Pattern ISO = Pattern.compile("(?<year>\\d{4})-(?<month>\\d{2})-(?<day>\\d{2})");
    private static final Pattern LOCAL = Pattern.compile("(?<day>\\d{1,2})\\s*(?<month>[^\\d\\s.]+)\\.?\\s*(?<year>\\d{4})");
    private static final Map<String, Integer> MONTHS = Map.ofEntries(
        Map.entry("jan", 1), Map.entry("january", 1), Map.entry("янв", 1),
        Map.entry("feb", 2), Map.entry("february", 2), Map.entry("фев", 2),
        Map.entry("mar", 3), Map.entry("march", 3), Map.entry("мар", 3),
        Map.entry("apr", 4), Map.entry("april", 4), Map.entry("апр", 4),
        Map.entry("may", 5), Map.entry("май", 5), Map.entry("мая", 5),
        Map.entry("jun", 6), Map.entry("june", 6), Map.entry("июн", 6),
        Map.entry("jul", 7), Map.entry("july", 7), Map.entry("июл", 7),
        Map.entry("aug", 8), Map.entry("august", 8), Map.entry("авг", 8),
        Map.entry("sep", 9), Map.entry("sept", 9), Map.entry("september", 9), Map.entry("сен", 9),
        Map.entry("oct", 10), Map.entry("october", 10), Map.entry("окт", 10),
        Map.entry("nov", 11), Map.entry("november", 11), Map.entry("ноя", 11),
        Map.entry("dec", 12), Map.entry("december", 12), Map.entry("дек", 12)
    );

    private SessionAssign() {}

    public static List<WorldSession> load(Path minecraftDir) {
        List<WorldSession> sessions = new ArrayList<>();
        if (minecraftDir == null) {
            return sessions;
        }
        String currentWorld = null;
        LocalDateTime currentStart = null;
        for (Path path : logFiles(minecraftDir)) {
            List<String> lines;
            try {
                lines = readLines(path);
            } catch (IOException ignored) {
                continue;
            }
            for (String line : lines) {
                Matcher stampMatch = STAMP.matcher(line);
                if (!stampMatch.find()) {
                    continue;
                }
                LocalDateTime timestamp = parseStamp(stampMatch.group("stamp"));
                if (timestamp == null) {
                    continue;
                }
                Matcher level = LEVEL.matcher(line);
                if (level.find()) {
                    String world = level.group("world");
                    if (!world.equals(currentWorld)) {
                        if (currentWorld != null && currentStart != null) {
                            sessions.add(new WorldSession(currentWorld, currentStart, timestamp));
                        }
                        currentWorld = world;
                        currentStart = timestamp;
                    }
                    continue;
                }
                if (line.contains("Stopping singleplayer server") || line.endsWith("Stopping server")) {
                    if (currentWorld != null && currentStart != null) {
                        sessions.add(new WorldSession(currentWorld, currentStart, timestamp));
                    }
                    currentWorld = null;
                    currentStart = null;
                }
            }
        }
        if (currentWorld != null && currentStart != null) {
            sessions.add(new WorldSession(currentWorld, currentStart, null));
        }
        sessions.sort(Comparator.comparing(session -> session.start));
        return sessions;
    }

    public static boolean belongs(
        LocalDateTime timestamp,
        String sourceFile,
        String worldName,
        Path ownLogs,
        List<WorldSession> sessions
    ) {
        String active = sessions.isEmpty() ? null : worldAt(sessions, timestamp);
        if (active != null) {
            return active.equals(worldName);
        }
        try {
            return Path.of(sourceFile).toAbsolutePath().normalize().startsWith(ownLogs.toAbsolutePath().normalize());
        } catch (Exception error) {
            return false;
        }
    }

    private static String worldAt(List<WorldSession> sessions, LocalDateTime timestamp) {
        String matched = null;
        for (WorldSession session : sessions) {
            if (timestamp.isBefore(session.start)) {
                continue;
            }
            if (session.end != null && timestamp.isAfter(session.end)) {
                continue;
            }
            matched = session.world;
        }
        return matched;
    }

    private static List<Path> logFiles(Path minecraftDir) {
        Path logs = minecraftDir.resolve("logs");
        List<Path> files = new ArrayList<>();
        if (!Files.isDirectory(logs)) {
            return files;
        }
        try (var stream = Files.list(logs)) {
            stream.filter(Files::isRegularFile).forEach(path -> {
                String name = path.getFileName().toString();
                if ((name.equals("latest.log") || name.endsWith(".log") || name.endsWith(".log.gz")) && !name.startsWith("debug")) {
                    files.add(path);
                }
            });
        } catch (IOException ignored) {
        }
        files.sort(Comparator.comparing((Path path) -> {
            try {
                return Files.getLastModifiedTime(path).toMillis();
            } catch (IOException error) {
                return 0L;
            }
        }).thenComparing(path -> path.getFileName().toString()));
        return files;
    }

    private static List<String> readLines(Path path) throws IOException {
        if (path.getFileName().toString().endsWith(".gz")) {
            try (GZIPInputStream gzip = new GZIPInputStream(Files.newInputStream(path))) {
                return List.of(new String(gzip.readAllBytes(), StandardCharsets.UTF_8).split("\\R"));
            }
        }
        return Files.readAllLines(path, StandardCharsets.UTF_8);
    }

    private static LocalDateTime parseStamp(String stamp) {
        Matcher time = TIME.matcher(stamp);
        if (!time.find()) {
            return null;
        }
        String[] parts = time.group("time").split(":");
        int hour = Integer.parseInt(parts[0]);
        int minute = Integer.parseInt(parts[1]);
        int second = Integer.parseInt(parts[2]);
        Matcher iso = ISO.matcher(stamp);
        if (iso.find()) {
            return LocalDateTime.of(Integer.parseInt(iso.group("year")), Integer.parseInt(iso.group("month")), Integer.parseInt(iso.group("day")), hour, minute, second);
        }
        Matcher local = LOCAL.matcher(stamp);
        if (!local.find()) {
            return null;
        }
        String token = local.group("month").replace(".", "").toLowerCase(Locale.ROOT);
        Integer month = MONTHS.get(token);
        if (month == null && token.length() >= 3) {
            month = MONTHS.get(token.substring(0, 3));
        }
        if (month == null) {
            return null;
        }
        return LocalDateTime.of(Integer.parseInt(local.group("year")), month, Integer.parseInt(local.group("day")), hour, minute, second);
    }

    public record WorldSession(String world, LocalDateTime start, LocalDateTime end) {}
}
