package omg.mod.track;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import omg.mod.Blocks;

public final class LogParser {
    private static final DateTimeFormatter MILLIS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static final DateTimeFormatter SECONDS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern PLACE = Pattern.compile(
        "^\\[(?<ts>[^\\]]+)\\] PLACED (?<block>\\S+) at (?<x>-?\\d+), (?<y>-?\\d+), (?<z>-?\\d+)(?: replaced (?<replaced>\\S+))?\\s*$"
    );
    private static final Pattern BREAK = Pattern.compile(
        "^\\[(?<ts>[^\\]]+)\\] BROKE (?<block>\\S+) at (?<x>-?\\d+), (?<y>-?\\d+), (?<z>-?\\d+)(?: replaced (?<replaced>\\S+))?\\s*$"
    );
    private static final Pattern COMMAND = Pattern.compile("^\\[(?<ts>[^\\]]+)\\] (?<command>.+?)\\s*$");
    private static final Pattern SELECT = Pattern.compile(
        "^\\[(?<ts>[^\\]]+)\\] SELECT (?<which>pos1|pos2) (?<x>-?\\d+), (?<y>-?\\d+), (?<z>-?\\d+) item (?<item>\\S+) at (?<px>-?\\d+), (?<py>-?\\d+), (?<pz>-?\\d+)\\s*$"
    );
    private static final Pattern BRUSH = Pattern.compile(
        "^\\[(?<ts>[^\\]]+)\\] BRUSH (?<click>left|right) (?<item>\\S+) at (?<x>-?\\d+), (?<y>-?\\d+), (?<z>-?\\d+) \\| at (?<px>-?\\d+), (?<py>-?\\d+), (?<pz>-?\\d+)(?: \\| dir (?<dir>north|south|east|west|up|down))?\\s*$"
    );
    private static final Pattern META = Pattern.compile(
        "^(?<command>.*?)(?: \\| at (?<px>-?\\d+), (?<py>-?\\d+), (?<pz>-?\\d+))(?: \\| dir (?<dir>north|south|east|west|up|down))?(?: \\| schem (?<schem>.+?))?(?: \\| pos1 (?<x1>-?\\d+), (?<y1>-?\\d+), (?<z1>-?\\d+))?(?: \\| pos2 (?<x2>-?\\d+), (?<y2>-?\\d+), (?<z2>-?\\d+))?\\s*$"
    );
    private static final Pattern COORD = Pattern.compile("^(?<rel>~)?(?<num>-?\\d+)?$");
    private static final Set<String> FILL_MODES = Set.of("destroy", "hollow", "keep", "outline", "replace", "strict");
    private static final Set<String> SETBLOCK_MODES = Set.of("destroy", "keep", "replace", "strict");
    private static final Set<String> CLONE_MASKS = Set.of("replace", "masked", "filtered");
    private static final Set<String> CLONE_MODES = Set.of("force", "move", "normal");
    private static final Set<String> PLACE_KINDS = Set.of("feature", "jigsaw", "structure", "template");
    private static final Set<String> EDIT_HEADS = Set.of("fill", "setblock", "clone", "place", "structure");
    private static final Set<String> WE_HEADS = Set.of(
        "wand", "set", "replace", "re", "rep", "copy", "paste", "cut", "undo", "redo",
        "pos1", "pos2", "hpos1", "hpos2", "sel", "desel", "expand", "contract", "shift",
        "outset", "inset", "move", "stack", "walls", "faces", "outline", "overlay",
        "naturalize", "smooth", "deform", "forest", "flora", "drain", "fixwater", "fixlava",
        "snow", "thaw", "green", "pumpkins", "schem", "schematic", "scheme", "hcyl", "cyl",
        "sphere", "hsphere", "pyramid", "hpyramid", "line", "curve", "brush", "br", "mask",
        "tool", "none", "chunk", "distr", "count", "size", "regen", "rotate", "flip",
        "mirror", "clearclipboard", "toggleplace", "unstuck", "load", "save", "up",
        "ascend", "descend", "ceil", "thru", "jumpto"
    );

    private LogParser() {}

    public static LogEvent parse(String kindHint, String line, String source, String player) {
        String stripped = line.strip();
        if (stripped.isEmpty()) {
            return null;
        }
        if ("place".equals(kindHint)) {
            return parsePlace(stripped, source, player);
        }
        if ("break".equals(kindHint)) {
            return parseBreak(stripped, source, player);
        }
        return parseCommand(stripped, source, player);
    }

    public static LogEvent parsePlace(String line, String source, String player) {
        Matcher match = PLACE.matcher(line);
        if (!match.matches()) {
            return null;
        }
        LogEvent event = stamped(match.group("ts"), "place", source, line, player);
        event.pos = pos(match);
        event.block = Blocks.normalize(match.group("block"));
        if (match.group("replaced") != null) {
            event.extra.put("replaced", Blocks.normalize(match.group("replaced")));
        }
        return event;
    }

    public static LogEvent parseBreak(String line, String source, String player) {
        Matcher match = BREAK.matcher(line);
        if (!match.matches()) {
            return null;
        }
        LogEvent event = stamped(match.group("ts"), "break", source, line, player);
        event.pos = pos(match);
        event.block = Blocks.normalize(match.group("block"));
        if (match.group("replaced") != null) {
            event.extra.put("replaced", Blocks.normalize(match.group("replaced")));
        }
        return event;
    }

    public static LogEvent parseCommand(String line, String source, String player) {
        LogEvent selected = parseSelect(line, source, player);
        if (selected != null) {
            return selected;
        }
        LogEvent brush = parseBrush(line, source, player);
        if (brush != null) {
            return brush;
        }
        Matcher match = COMMAND.matcher(line);
        if (!match.matches()) {
            return null;
        }
        String[] split = splitMetadata(match.group("command").strip());
        String command = split[0];
        Map<String, Object> metadata = parseMetadata(split[1]);
        LogEvent event = stamped(match.group("ts"), "command", source, line, player);
        event.command = command;
        event.extra.putAll(metadata);
        String normalized = normalizeCommand(command);
        if (isWorldEdit(command)) {
            event.kind = "worldedit";
            return event;
        }
        Map<String, Object> fill = parseFill(normalized, ints(event.extra.get("player_pos")));
        if (fill != null) {
            return edit(event, "fill", fill, (String) fill.remove("block"));
        }
        Map<String, Object> setblock = parseSetblock(normalized, ints(event.extra.get("player_pos")));
        if (setblock != null) {
            event.pos = new Pos((int) setblock.remove("x"), (int) setblock.remove("y"), (int) setblock.remove("z"));
            return edit(event, "setblock", setblock, (String) setblock.remove("block"));
        }
        Map<String, Object> clone = parseClone(normalized, ints(event.extra.get("player_pos")));
        if (clone != null) {
            return edit(event, "clone", clone, null);
        }
        Map<String, Object> placed = parsePlaceCommand(normalized, ints(event.extra.get("player_pos")));
        if (placed != null) {
            return edit(event, "place_structure", placed, null);
        }
        Map<String, Object> structure = parseStructure(normalized, ints(event.extra.get("player_pos")));
        if (structure != null) {
            return edit(event, "place_structure", structure, null);
        }
        String head = head(normalized);
        if (EDIT_HEADS.contains(head)) {
            event.kind = "unsupported";
            event.extra.put("reason", "incomplete or unsupported " + head + " command");
            return event;
        }
        if ("function".equals(head(normalized))) {
            event.kind = "function";
            String[] parts = normalized.split("\\s+");
            event.extra.put("function", parts.length > 1 ? parts[1] : "");
            return event;
        }
        event.kind = "ignored_command";
        return event;
    }

    public static String normalizeCommand(String command) {
        String text = command == null ? "" : command.strip();
        if (text.startsWith("/")) {
            text = text.substring(1);
        }
        return text.strip();
    }

    public static String head(String command) {
        String text = normalizeCommand(command);
        if (text.isEmpty()) {
            return "";
        }
        String head = text.split("\\s+")[0].toLowerCase(Locale.ROOT);
        if (head.startsWith("/")) {
            head = head.substring(1);
        }
        int colon = head.lastIndexOf(':');
        return colon >= 0 ? head.substring(colon + 1) : head;
    }

    public static boolean isWorldEdit(String command) {
        String raw = command.strip();
        if (raw.startsWith("//")) {
            return true;
        }
        String head = head(raw);
        if (Set.of("fill", "setblock", "clone", "place", "structure", "function").contains(head)) {
            return false;
        }
        return WE_HEADS.contains(head);
    }

    public static Map<String, String> parseOmgAction(String command) {
        String target = functionName(command);
        if (target == null) {
            return null;
        }
        if (target.equals("load") || target.equals("load_default") || target.startsWith("apply/")) {
            return Map.of("kind", "internal");
        }
        if (target.startsWith("switch_")) {
            String branch = target.substring("switch_".length());
            return branch.isEmpty() ? null : Map.of("kind", "switch", "branch", branch);
        }
        if (target.startsWith("merge_")) {
            String rest = target.substring("merge_".length());
            int into = rest.indexOf("_into_");
            if (into >= 0) {
                String source = rest.substring(0, into);
                String dest = rest.substring(into + "_into_".length());
                if (source.isEmpty() || dest.isEmpty()) {
                    return null;
                }
                return Map.of("kind", "merge", "branch", source, "into", dest);
            }
            return rest.isEmpty() ? null : Map.of("kind", "merge", "branch", rest);
        }
        if (target.startsWith("rebase_")) {
            String rest = target.substring("rebase_".length());
            int onto = rest.indexOf("_onto_");
            if (onto >= 0) {
                String branch = rest.substring(0, onto);
                String targetBranch = rest.substring(onto + "_onto_".length());
                if (branch.isEmpty() || targetBranch.isEmpty()) {
                    return null;
                }
                return Map.of("kind", "rebase", "branch", branch, "onto", targetBranch);
            }
            return rest.isEmpty() ? null : Map.of("kind", "rebase", "onto", rest);
        }
        String commit = restoreCommit(target);
        return commit == null ? null : Map.of("kind", "restore", "commit_id", commit);
    }

    public static String functionName(String command) {
        String normalized = normalizeCommand(command);
        if (!"function".equals(head(normalized))) {
            return null;
        }
        String[] parts = normalized.split("\\s+");
        if (parts.length < 2) {
            return null;
        }
        String target = parts[1];
        if (target.startsWith("omg:")) {
            return target.substring(4);
        }
        return target.contains(":") ? null : target;
    }

    public static boolean isOmgRestore(String command) {
        String normalized = normalizeCommand(command == null ? "" : command);
        String[] parts = normalized.split("\\s+");
        return parts.length >= 2 && "function".equals(head(normalized)) && parts[1].startsWith("omg:");
    }

    public static List<String> splitArgs(String text) {
        List<String> args = new ArrayList<>();
        StringBuilder buf = new StringBuilder();
        int square = 0;
        int curly = 0;
        char quote = 0;
        boolean escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quote != 0) {
                buf.append(ch);
                if (escaped) {
                    escaped = false;
                } else if (ch == '\\') {
                    escaped = true;
                } else if (ch == quote) {
                    quote = 0;
                }
                continue;
            }
            if (ch == '"' || ch == '\'') {
                quote = ch;
                buf.append(ch);
                continue;
            }
            if (ch == '[') {
                square++;
                buf.append(ch);
                continue;
            }
            if (ch == ']') {
                square = Math.max(square - 1, 0);
                buf.append(ch);
                continue;
            }
            if (ch == '{') {
                curly++;
                buf.append(ch);
                continue;
            }
            if (ch == '}') {
                curly = Math.max(curly - 1, 0);
                buf.append(ch);
                continue;
            }
            if (Character.isWhitespace(ch) && square == 0 && curly == 0) {
                if (!buf.isEmpty()) {
                    args.add(buf.toString());
                    buf.setLength(0);
                }
                continue;
            }
            buf.append(ch);
        }
        if (!buf.isEmpty()) {
            args.add(buf.toString());
        }
        return args;
    }

    public static List<Pos> iterPositions(int x1, int y1, int z1, int x2, int y2, int z2) {
        List<Pos> positions = new ArrayList<>();
        int minX = Math.min(x1, x2);
        int maxX = Math.max(x1, x2);
        int minY = Math.min(y1, y2);
        int maxY = Math.max(y1, y2);
        int minZ = Math.min(z1, z2);
        int maxZ = Math.max(z1, z2);
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    positions.add(new Pos(x, y, z));
                }
            }
        }
        return positions;
    }

    public static int fillVolume(Map<String, Object> extra) {
        return (Math.abs(i(extra, "x2") - i(extra, "x1")) + 1)
            * (Math.abs(i(extra, "y2") - i(extra, "y1")) + 1)
            * (Math.abs(i(extra, "z2") - i(extra, "z1")) + 1);
    }

    public static boolean fillMatches(String current, String filter) {
        current = Blocks.normalize(current);
        String name = filter.strip();
        Map<String, String> props = new LinkedHashMap<>();
        int bracket = name.indexOf('[');
        if (bracket >= 0 && name.endsWith("]")) {
            String raw = name.substring(bracket + 1, name.length() - 1);
            name = name.substring(0, bracket);
            if (!raw.isBlank()) {
                for (String part : raw.split(",")) {
                    int eq = part.indexOf('=');
                    if (eq > 0) {
                        props.put(part.substring(0, eq).strip(), part.substring(eq + 1).strip());
                    }
                }
            }
        }
        if (!name.contains(":")) {
            name = "minecraft:" + name;
        }
        if (!props.isEmpty()) {
            return current.equals(Blocks.normalize(filter));
        }
        int cut = current.indexOf('[');
        return (cut < 0 ? current : current.substring(0, cut)).equals(name);
    }

    public static boolean fillShell(Pos pos, Map<String, Object> extra, String mode) {
        int minX = Math.min(i(extra, "x1"), i(extra, "x2"));
        int maxX = Math.max(i(extra, "x1"), i(extra, "x2"));
        int minY = Math.min(i(extra, "y1"), i(extra, "y2"));
        int maxY = Math.max(i(extra, "y1"), i(extra, "y2"));
        int minZ = Math.min(i(extra, "z1"), i(extra, "z2"));
        int maxZ = Math.max(i(extra, "z1"), i(extra, "z2"));
        boolean face = pos.x() == minX || pos.x() == maxX || pos.y() == minY || pos.y() == maxY || pos.z() == minZ || pos.z() == maxZ;
        if ("outline".equals(mode) || "hollow".equals(mode)) {
            return face;
        }
        return true;
    }

    public static int kindOrder(String kind) {
        return switch (kind) {
            case "fill", "setblock", "clone", "place_structure", "worldedit_select", "worldedit_brush", "worldedit" -> 0;
            case "break" -> 1;
            case "place" -> 2;
            default -> 3;
        };
    }

    @SuppressWarnings("unchecked")
    public static List<Integer> ints(Object value) {
        if (!(value instanceof List<?> list) || list.size() < 3) {
            return null;
        }
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            out.add(((Number) list.get(i)).intValue());
        }
        return out;
    }

    public static int i(Map<String, Object> extra, String key) {
        return ((Number) extra.get(key)).intValue();
    }

    private static LogEvent parseSelect(String line, String source, String player) {
        Matcher match = SELECT.matcher(line);
        if (!match.matches()) {
            return null;
        }
        LogEvent event = stamped(match.group("ts"), "worldedit_select", source, line, player);
        event.pos = pos(match);
        event.extra.put("which", match.group("which"));
        event.extra.put("item", match.group("item"));
        event.extra.put("player_pos", List.of(intg(match, "px"), intg(match, "py"), intg(match, "pz")));
        return event;
    }

    private static LogEvent parseBrush(String line, String source, String player) {
        Matcher match = BRUSH.matcher(line);
        if (!match.matches()) {
            return null;
        }
        LogEvent event = stamped(match.group("ts"), "worldedit_brush", source, line, player);
        event.pos = pos(match);
        event.extra.put("click", match.group("click"));
        event.extra.put("item", match.group("item"));
        event.extra.put("player_pos", List.of(intg(match, "px"), intg(match, "py"), intg(match, "pz")));
        if (match.group("dir") != null) {
            event.extra.put("dir", match.group("dir"));
        }
        return event;
    }

    private static Map<String, Object> parseFill(String normalized, List<Integer> player) {
        List<String> parts = splitArgs(normalized);
        if (parts.size() < 8 || !"fill".equalsIgnoreCase(parts.get(0))) {
            return null;
        }
        int[] start = parsePos(parts, 1, player);
        if (start == null) {
            return null;
        }
        int[] end = parsePos(parts, start[3], player);
        if (end == null || end[3] >= parts.size()) {
            return null;
        }
        String mode = "replace";
        String filter = null;
        List<String> rest = parts.subList(end[3] + 1, parts.size());
        if (!rest.isEmpty()) {
            mode = rest.get(0).toLowerCase(Locale.ROOT);
            if (!FILL_MODES.contains(mode)) {
                return null;
            }
            if ("replace".equals(mode) && rest.size() >= 2) {
                filter = rest.get(1);
            } else if (rest.size() > 1) {
                return null;
            }
        }
        Map<String, Object> extra = box(start, end);
        extra.put("block", Blocks.normalize(parts.get(end[3])));
        extra.put("mode", mode.equals("strict") || mode.equals("destroy") ? "replace" : mode);
        extra.put("filter", filter);
        return extra;
    }

    private static Map<String, Object> parseSetblock(String normalized, List<Integer> player) {
        List<String> parts = splitArgs(normalized);
        if (parts.size() < 5 || !"setblock".equalsIgnoreCase(parts.get(0))) {
            return null;
        }
        int[] pos = parsePos(parts, 1, player);
        if (pos == null || pos[3] >= parts.size()) {
            return null;
        }
        String mode = "replace";
        List<String> rest = parts.subList(pos[3] + 1, parts.size());
        if (!rest.isEmpty()) {
            if (rest.size() != 1 || !SETBLOCK_MODES.contains(rest.get(0).toLowerCase(Locale.ROOT))) {
                return null;
            }
            mode = rest.get(0).toLowerCase(Locale.ROOT);
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("x", pos[0]);
        extra.put("y", pos[1]);
        extra.put("z", pos[2]);
        extra.put("block", Blocks.normalize(parts.get(pos[3])));
        extra.put("mode", mode.equals("strict") || mode.equals("destroy") ? "replace" : mode);
        return extra;
    }

    private static Map<String, Object> parseClone(String normalized, List<Integer> player) {
        List<String> parts = splitArgs(normalized);
        if (parts.isEmpty() || !"clone".equalsIgnoreCase(parts.get(0))) {
            return null;
        }
        int index = 1;
        String sourceDimension = null;
        String targetDimension = null;
        if (index < parts.size() && "from".equalsIgnoreCase(parts.get(index))) {
            if (index + 1 >= parts.size()) {
                return null;
            }
            sourceDimension = parts.get(index + 1);
            index += 2;
        }
        int[] begin = parsePos(parts, index, player);
        if (begin == null) {
            return null;
        }
        int[] end = parsePos(parts, begin[3], player);
        if (end == null) {
            return null;
        }
        index = end[3];
        if (index < parts.size() && "to".equalsIgnoreCase(parts.get(index))) {
            if (index + 1 >= parts.size()) {
                return null;
            }
            targetDimension = parts.get(index + 1);
            index += 2;
        }
        int[] dest = parsePos(parts, index, player);
        if (dest == null) {
            return null;
        }
        String mask = "replace";
        String mode = "normal";
        String filter = null;
        List<String> rest = new ArrayList<>();
        for (String item : parts.subList(dest[3], parts.size())) {
            String lower = item.toLowerCase(Locale.ROOT);
            rest.add(CLONE_MASKS.contains(lower) || CLONE_MODES.contains(lower) || "strict".equals(lower) ? lower : item);
        }
        int cursor = 0;
        if (cursor < rest.size() && "strict".equals(rest.get(cursor))) {
            cursor++;
        }
        if (cursor < rest.size() && ("replace".equals(rest.get(cursor)) || "masked".equals(rest.get(cursor)))) {
            mask = rest.get(cursor++);
        } else if (cursor < rest.size() && "filtered".equals(rest.get(cursor))) {
            if (cursor + 1 >= rest.size()) {
                return null;
            }
            mask = "filtered";
            filter = rest.get(cursor + 1);
            cursor += 2;
        }
        if (cursor < rest.size() && CLONE_MODES.contains(rest.get(cursor))) {
            mode = rest.get(cursor++);
        }
        if (cursor != rest.size()) {
            return null;
        }
        Map<String, Object> extra = box(begin, end);
        extra.put("dx", dest[0]);
        extra.put("dy", dest[1]);
        extra.put("dz", dest[2]);
        extra.put("mask", mask);
        extra.put("mode", mode);
        extra.put("filter", filter);
        extra.put("source_dimension", sourceDimension);
        extra.put("target_dimension", targetDimension);
        return extra;
    }

    private static Map<String, Object> parsePlaceCommand(String normalized, List<Integer> player) {
        List<String> parts = splitArgs(normalized);
        if (parts.size() < 3 || !"place".equalsIgnoreCase(parts.get(0))) {
            return null;
        }
        String kind = parts.get(1).toLowerCase(Locale.ROOT);
        if (!PLACE_KINDS.contains(kind)) {
            return null;
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("place_kind", kind);
        extra.put("target", parts.get(2));
        int posIndex;
        if ("jigsaw".equals(kind)) {
            if (parts.size() < 5) {
                return null;
            }
            extra.put("jigsaw_target", parts.get(3));
            extra.put("max_depth", parts.get(4));
            posIndex = 5;
        } else {
            posIndex = 3;
        }
        if (posIndex < parts.size() && coord(parts.get(posIndex), player == null ? null : player.get(0)) != null) {
            int[] pos = parsePos(parts, posIndex, player);
            if (pos == null) {
                return null;
            }
            extra.put("x", pos[0]);
            extra.put("y", pos[1]);
            extra.put("z", pos[2]);
            extra.put("rest", new ArrayList<>(parts.subList(pos[3], parts.size())));
        } else if (player != null) {
            extra.put("x", player.get(0));
            extra.put("y", player.get(1));
            extra.put("z", player.get(2));
            extra.put("rest", new ArrayList<>(parts.subList(Math.min(posIndex, parts.size()), parts.size())));
        } else {
            extra.put("rest", new ArrayList<>(parts.subList(Math.min(posIndex, parts.size()), parts.size())));
        }
        return extra;
    }

    private static Map<String, Object> parseStructure(String normalized, List<Integer> player) {
        List<String> parts = splitArgs(normalized);
        if (parts.size() < 2 || !"structure".equalsIgnoreCase(parts.get(0))) {
            return null;
        }
        String action = parts.get(1).toLowerCase(Locale.ROOT);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("action", action);
        extra.put("target", parts.size() > 2 ? parts.get(2) : "");
        if ("load".equals(action) && parts.size() >= 6) {
            int[] pos = parsePos(parts, 3, player);
            if (pos == null) {
                return null;
            }
            extra.put("x", pos[0]);
            extra.put("y", pos[1]);
            extra.put("z", pos[2]);
        } else if ("save".equals(action) && parts.size() >= 9) {
            int[] begin = parsePos(parts, 3, player);
            if (begin == null) {
                return null;
            }
            int[] end = parsePos(parts, begin[3], player);
            if (end == null) {
                return null;
            }
            extra.put("begin", List.of(begin[0], begin[1], begin[2]));
            extra.put("end", List.of(end[0], end[1], end[2]));
        } else if (!Set.of("save", "load", "delete").contains(action)) {
            return null;
        }
        return extra;
    }

    private static int[] parsePos(List<String> parts, int index, List<Integer> player) {
        if (index + 2 >= parts.size()) {
            return null;
        }
        Integer x = coord(parts.get(index), player == null ? null : player.get(0));
        Integer y = coord(parts.get(index + 1), player == null ? null : player.get(1));
        Integer z = coord(parts.get(index + 2), player == null ? null : player.get(2));
        if (x == null || y == null || z == null) {
            return null;
        }
        return new int[] {x, y, z, index + 3};
    }

    private static Integer coord(String token, Integer origin) {
        Matcher match = COORD.matcher(token);
        if (!match.matches()) {
            return null;
        }
        if (match.group("rel") != null) {
            if (origin == null) {
                return null;
            }
            return origin + Integer.parseInt(match.group("num") == null ? "0" : match.group("num"));
        }
        return match.group("num") == null ? null : Integer.parseInt(match.group("num"));
    }

    private static Map<String, Object> box(int[] start, int[] end) {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("x1", start[0]);
        extra.put("y1", start[1]);
        extra.put("z1", start[2]);
        extra.put("x2", end[0]);
        extra.put("y2", end[1]);
        extra.put("z2", end[2]);
        return extra;
    }

    private static LogEvent edit(LogEvent event, String kind, Map<String, Object> parsed, String block) {
        Integer seq = event.seq;
        Object playerPos = event.extra.get("player_pos");
        event.kind = kind;
        event.block = block;
        event.extra.clear();
        event.extra.putAll(parsed);
        if (seq != null) {
            event.extra.put("seq", seq);
            event.seq = seq;
        }
        if (playerPos != null) {
            event.extra.put("player_pos", playerPos);
        }
        return event;
    }

    private static String restoreCommit(String target) {
        int cut = target.lastIndexOf('_');
        if (cut < 0 || cut == target.length() - 1) {
            return null;
        }
        String id = target.substring(cut + 1);
        return id.matches("[0-9a-f]{12}") ? id : null;
    }

    private static String[] splitMetadata(String command) {
        Matcher match = META.matcher(command);
        if (!match.matches() || match.group("px") == null) {
            return new String[] {command, ""};
        }
        return new String[] {match.group("command").strip(), command};
    }

    private static Map<String, Object> parseMetadata(String command) {
        Map<String, Object> extra = new LinkedHashMap<>();
        if (command.isEmpty()) {
            return extra;
        }
        Matcher match = META.matcher(command);
        if (!match.matches() || match.group("px") == null) {
            return extra;
        }
        extra.put("player_pos", List.of(intg(match, "px"), intg(match, "py"), intg(match, "pz")));
        if (match.group("dir") != null) {
            extra.put("dir", match.group("dir"));
        }
        if (match.group("schem") != null) {
            extra.put("schematic", match.group("schem").strip());
        }
        if (match.group("x1") != null) {
            extra.put("pos1", List.of(intg(match, "x1"), intg(match, "y1"), intg(match, "z1")));
        }
        if (match.group("x2") != null) {
            extra.put("pos2", List.of(intg(match, "x2"), intg(match, "y2"), intg(match, "z2")));
        }
        return extra;
    }

    private static LogEvent stamped(String stamp, String kind, String source, String raw, String player) {
        LogEvent event = new LogEvent();
        String text = stamp.strip();
        Integer seq = null;
        int mark = text.lastIndexOf(" #");
        if (mark >= 0) {
            seq = Integer.parseInt(text.substring(mark + 2));
            text = text.substring(0, mark);
        }
        event.timestamp = parseTime(text);
        event.seq = seq;
        if (seq != null) {
            event.extra.put("seq", seq);
        }
        event.kind = kind;
        event.sourceFile = source;
        event.raw = raw;
        event.player = player;
        return event;
    }

    private static LocalDateTime parseTime(String text) {
        try {
            return LocalDateTime.parse(text, MILLIS);
        } catch (DateTimeParseException ignored) {
            return LocalDateTime.parse(text, SECONDS);
        }
    }

    private static Pos pos(Matcher match) {
        return new Pos(intg(match, "x"), intg(match, "y"), intg(match, "z"));
    }

    private static int intg(Matcher match, String name) {
        return Integer.parseInt(match.group(name));
    }
}
