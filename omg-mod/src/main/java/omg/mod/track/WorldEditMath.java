package omg.mod.track;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import omg.mod.Blocks;

public final class WorldEditMath {
    public static final int WORLD_MIN_Y = -64;
    public static final int WORLD_MAX_Y = 319;
    public static final int MAX_WE_VOLUME = 32768;
    public static final Set<String> SELECTION_OPS = Set.of(
        "wand", "pos1", "pos2", "hpos1", "hpos2", "expand", "contract", "shift",
        "outset", "inset", "desel", "sel", "toggleplace"
    );
    public static final Set<String> EDIT_OPS = Set.of(
        "set", "replace", "walls", "faces", "copy", "cut", "paste", "rotate", "flip",
        "stack", "move", "undo", "redo", "cyl", "hcyl", "sphere", "hsphere", "pyramid", "hpyramid"
    );
    public static final Set<String> NAV_OPS = Set.of("thru", "unstuck", "up", "ascend", "descend", "ceil", "jumpto");
    private static final Map<String, int[]> CARDINAL = Map.ofEntries(
        Map.entry("north", new int[] {0, 0, -1}),
        Map.entry("n", new int[] {0, 0, -1}),
        Map.entry("south", new int[] {0, 0, 1}),
        Map.entry("s", new int[] {0, 0, 1}),
        Map.entry("west", new int[] {-1, 0, 0}),
        Map.entry("w", new int[] {-1, 0, 0}),
        Map.entry("east", new int[] {1, 0, 0}),
        Map.entry("e", new int[] {1, 0, 0}),
        Map.entry("up", new int[] {0, 1, 0}),
        Map.entry("u", new int[] {0, 1, 0}),
        Map.entry("down", new int[] {0, -1, 0}),
        Map.entry("d", new int[] {0, -1, 0})
    );
    private static final Map<String, String> LEFT_OF = Map.of("north", "west", "west", "south", "south", "east", "east", "north");
    private static final Map<String, String> RIGHT_OF = Map.of("north", "east", "east", "south", "south", "west", "west", "north");
    private static final Map<String, String> OPPOSITE = Map.of(
        "north", "south", "south", "north", "west", "east", "east", "west", "up", "down", "down", "up"
    );
    private static final Map<String, String> ALIASES = Map.of(
        "re", "replace", "rep", "replace", "outline", "faces", "mirror", "flip", "/set", "set"
    );

    private WorldEditMath() {}

    public static ParsedCommand parse(String command) {
        String raw = LogParser.normalizeCommand(command);
        while (raw.startsWith("/")) {
            raw = raw.substring(1);
        }
        List<String> parts = LogParser.splitArgs(raw);
        ParsedCommand parsed = new ParsedCommand();
        if (parts.isEmpty()) {
            parsed.op = "";
            return parsed;
        }
        parsed.op = ALIASES.getOrDefault(parts.get(0).toLowerCase(Locale.ROOT), parts.get(0).toLowerCase(Locale.ROOT));
        splitFlags(parts.subList(1, parts.size()), parsed);
        return parsed;
    }

    public static String parseSimpleBlock(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        if (token.contains(",") || token.contains("%") || token.contains("*") || token.contains("#")) {
            return null;
        }
        if (token.equals("0") || token.equals("air") || token.equals("minecraft:air")) {
            return Blocks.AIR;
        }
        return Blocks.normalize(token);
    }

    public static Integer parseCoordToken(String token, Integer origin) {
        if (token.startsWith("^")) {
            return null;
        }
        if (token.startsWith("~")) {
            if (origin == null) {
                return null;
            }
            String rest = token.substring(1);
            return origin + (rest.isEmpty() ? 0 : Integer.parseInt(rest));
        }
        try {
            return Integer.parseInt(token);
        } catch (NumberFormatException error) {
            return null;
        }
    }

    public static List<Integer> parsePosition(List<String> tokens, List<Integer> playerPos) {
        if (tokens.size() < 3) {
            return playerPos == null ? null : new ArrayList<>(playerPos);
        }
        Integer ox = playerPos == null ? null : playerPos.get(0);
        Integer oy = playerPos == null ? null : playerPos.get(1);
        Integer oz = playerPos == null ? null : playerPos.get(2);
        Integer x = parseCoordToken(tokens.get(0), ox);
        Integer y = parseCoordToken(tokens.get(1), oy);
        Integer z = parseCoordToken(tokens.get(2), oz);
        if (x == null || y == null || z == null) {
            return null;
        }
        return List.of(x, y, z);
    }

    public static List<int[]> resolveDirections(String token, String facing) {
        if (token == null || token.isBlank()) {
            return CARDINAL.containsKey(facing) ? List.of(CARDINAL.get(facing)) : null;
        }
        List<int[]> directions = new ArrayList<>();
        for (String part : token.split(",")) {
            String name = part.strip().toLowerCase(Locale.ROOT);
            if (Set.of("me", "forward", "f", "aim").contains(name)) {
                if (!CARDINAL.containsKey(facing)) {
                    return null;
                }
                name = facing;
            } else if (Set.of("back", "b").contains(name)) {
                if (!OPPOSITE.containsKey(facing)) {
                    return null;
                }
                name = OPPOSITE.get(facing);
            } else if (Set.of("left", "l").contains(name)) {
                if (!LEFT_OF.containsKey(facing)) {
                    return null;
                }
                name = LEFT_OF.get(facing);
            } else if (Set.of("right", "r").contains(name)) {
                if (!RIGHT_OF.containsKey(facing)) {
                    return null;
                }
                name = RIGHT_OF.get(facing);
            }
            if (!CARDINAL.containsKey(name)) {
                return null;
            }
            directions.add(CARDINAL.get(name));
        }
        return directions;
    }

    public static int[][] cuboidBounds(List<Integer> pos1, List<Integer> pos2) {
        return new int[][] {
            {Math.min(pos1.get(0), pos2.get(0)), Math.min(pos1.get(1), pos2.get(1)), Math.min(pos1.get(2), pos2.get(2))},
            {Math.max(pos1.get(0), pos2.get(0)), Math.max(pos1.get(1), pos2.get(1)), Math.max(pos1.get(2), pos2.get(2))}
        };
    }

    public static int cuboidVolume(List<Integer> pos1, List<Integer> pos2) {
        int[][] bounds = cuboidBounds(pos1, pos2);
        return (bounds[1][0] - bounds[0][0] + 1) * (bounds[1][1] - bounds[0][1] + 1) * (bounds[1][2] - bounds[0][2] + 1);
    }

    public static List<Pos> iterCuboid(List<Integer> pos1, List<Integer> pos2) {
        int[][] bounds = cuboidBounds(pos1, pos2);
        List<Pos> positions = new ArrayList<>();
        for (int x = bounds[0][0]; x <= bounds[1][0]; x++) {
            for (int y = bounds[0][1]; y <= bounds[1][1]; y++) {
                for (int z = bounds[0][2]; z <= bounds[1][2]; z++) {
                    positions.add(new Pos(x, y, z));
                }
            }
        }
        return positions;
    }

    public static boolean isWall(Pos pos, List<Integer> pos1, List<Integer> pos2) {
        int[][] bounds = cuboidBounds(pos1, pos2);
        return pos.x() == bounds[0][0] || pos.x() == bounds[1][0] || pos.z() == bounds[0][2] || pos.z() == bounds[1][2];
    }

    public static boolean isFace(Pos pos, List<Integer> pos1, List<Integer> pos2) {
        int[][] bounds = cuboidBounds(pos1, pos2);
        return pos.x() == bounds[0][0] || pos.x() == bounds[1][0]
            || pos.y() == bounds[0][1] || pos.y() == bounds[1][1]
            || pos.z() == bounds[0][2] || pos.z() == bounds[1][2];
    }

    public static List<Integer>[] expandSelection(List<Integer> pos1, List<Integer> pos2, int[] change) {
        List<Integer> first = new ArrayList<>(pos1);
        List<Integer> second = new ArrayList<>(pos2);
        for (int axis = 0; axis < 3; axis++) {
            int delta = change[axis];
            if (delta == 0) {
                continue;
            }
            if (delta > 0) {
                if (Math.max(first.get(axis), second.get(axis)) == first.get(axis)) {
                    first.set(axis, first.get(axis) + delta);
                } else {
                    second.set(axis, second.get(axis) + delta);
                }
            } else if (Math.min(first.get(axis), second.get(axis)) == first.get(axis)) {
                first.set(axis, first.get(axis) + delta);
            } else {
                second.set(axis, second.get(axis) + delta);
            }
        }
        first.set(1, clampY(first.get(1)));
        second.set(1, clampY(second.get(1)));
        return pair(first, second);
    }

    public static List<Integer>[] contractSelection(List<Integer> pos1, List<Integer> pos2, int[] change) {
        List<Integer> first = new ArrayList<>(pos1);
        List<Integer> second = new ArrayList<>(pos2);
        for (int axis = 0; axis < 3; axis++) {
            int delta = change[axis];
            if (delta == 0) {
                continue;
            }
            if (delta < 0) {
                if (Math.max(first.get(axis), second.get(axis)) == first.get(axis)) {
                    first.set(axis, first.get(axis) + delta);
                } else {
                    second.set(axis, second.get(axis) + delta);
                }
            } else if (Math.min(first.get(axis), second.get(axis)) == first.get(axis)) {
                first.set(axis, first.get(axis) + delta);
            } else {
                second.set(axis, second.get(axis) + delta);
            }
        }
        return pair(first, second);
    }

    public static List<Integer>[] shiftSelection(List<Integer> pos1, List<Integer> pos2, int[] change) {
        return pair(
            List.of(pos1.get(0) + change[0], pos1.get(1) + change[1], pos1.get(2) + change[2]),
            List.of(pos2.get(0) + change[0], pos2.get(1) + change[1], pos2.get(2) + change[2])
        );
    }

    public static List<Integer>[] expandVert(List<Integer> pos1, List<Integer> pos2) {
        List<Integer> first = new ArrayList<>(pos1);
        List<Integer> second = new ArrayList<>(pos2);
        if (first.get(1) <= second.get(1)) {
            first.set(1, WORLD_MIN_Y);
            second.set(1, WORLD_MAX_Y);
        } else {
            first.set(1, WORLD_MAX_Y);
            second.set(1, WORLD_MIN_Y);
        }
        return pair(first, second);
    }

    public static int offsetScale(List<Integer> pos1, List<Integer> pos2, int[] direction) {
        int[][] bounds = cuboidBounds(pos1, pos2);
        int sizeX = bounds[1][0] - bounds[0][0] + 1;
        int sizeY = bounds[1][1] - bounds[0][1] + 1;
        int sizeZ = bounds[1][2] - bounds[0][2] + 1;
        return Math.abs(direction[0]) * sizeX + Math.abs(direction[1]) * sizeY + Math.abs(direction[2]) * sizeZ;
    }

    public static List<Pos> cylinderPositions(List<Integer> origin, double radiusX, double radiusZ, int height, boolean filled) {
        radiusX = Math.max(1.0, radiusX) + 0.5;
        radiusZ = Math.max(1.0, radiusZ) + 0.5;
        if (height == 0) {
            return List.of();
        }
        int x0 = origin.get(0);
        int y0 = origin.get(1);
        int z0 = origin.get(2);
        if (height < 0) {
            height = -height;
            y0 -= height;
        }
        double invX = 1 / radiusX;
        double invZ = 1 / radiusZ;
        List<Pos> positions = new ArrayList<>();
        double nextXn = 0.0;
        for (int x = 0; x <= (int) Math.ceil(radiusX); x++) {
            double xn = nextXn;
            nextXn = (x + 1) * invX;
            double nextZn = 0.0;
            boolean stopX = false;
            for (int z = 0; z <= (int) Math.ceil(radiusZ); z++) {
                double zn = nextZn;
                nextZn = (z + 1) * invZ;
                if (xn * xn + zn * zn > 1) {
                    if (z == 0) {
                        stopX = true;
                    }
                    break;
                }
                if (!filled && (nextXn * nextXn + zn * zn) <= 1 && (xn * xn + nextZn * nextZn) <= 1) {
                    continue;
                }
                for (int y = 0; y < height; y++) {
                    positions.add(new Pos(x0 + x, y0 + y, z0 + z));
                    positions.add(new Pos(x0 - x, y0 + y, z0 + z));
                    positions.add(new Pos(x0 + x, y0 + y, z0 - z));
                    positions.add(new Pos(x0 - x, y0 + y, z0 - z));
                }
            }
            if (stopX) {
                break;
            }
        }
        return unique(positions);
    }

    public static List<Pos> spherePositions(List<Integer> origin, double radiusX, double radiusY, double radiusZ, boolean filled) {
        radiusX = Math.max(0.0, radiusX) + 0.5;
        radiusY = Math.max(0.0, radiusY) + 0.5;
        radiusZ = Math.max(0.0, radiusZ) + 0.5;
        double invX = 1 / radiusX;
        double invY = 1 / radiusY;
        double invZ = 1 / radiusZ;
        int x0 = origin.get(0);
        int y0 = origin.get(1);
        int z0 = origin.get(2);
        List<Pos> positions = new ArrayList<>();
        double nextXn = 0.0;
        for (int x = 0; x <= (int) Math.ceil(radiusX); x++) {
            double xn = nextXn;
            nextXn = (x + 1) * invX;
            double nextYn = 0.0;
            boolean stopX = false;
            for (int y = 0; y <= (int) Math.ceil(radiusY); y++) {
                double yn = nextYn;
                nextYn = (y + 1) * invY;
                double nextZn = 0.0;
                boolean stopY = false;
                for (int z = 0; z <= (int) Math.ceil(radiusZ); z++) {
                    double zn = nextZn;
                    nextZn = (z + 1) * invZ;
                    if (xn * xn + yn * yn + zn * zn > 1) {
                        if (z == 0) {
                            if (y == 0) {
                                stopX = true;
                            }
                            stopY = true;
                        }
                        break;
                    }
                    if (!filled
                        && nextXn * nextXn + yn * yn + zn * zn <= 1
                        && xn * xn + nextYn * nextYn + zn * zn <= 1
                        && xn * xn + yn * yn + nextZn * nextZn <= 1) {
                        continue;
                    }
                    positions.add(new Pos(x0 + x, y0 + y, z0 + z));
                    positions.add(new Pos(x0 - x, y0 + y, z0 + z));
                    positions.add(new Pos(x0 + x, y0 - y, z0 + z));
                    positions.add(new Pos(x0 + x, y0 + y, z0 - z));
                    positions.add(new Pos(x0 - x, y0 - y, z0 + z));
                    positions.add(new Pos(x0 + x, y0 - y, z0 - z));
                    positions.add(new Pos(x0 - x, y0 + y, z0 - z));
                    positions.add(new Pos(x0 - x, y0 - y, z0 - z));
                }
                if (stopY) {
                    break;
                }
            }
            if (stopX) {
                break;
            }
        }
        return unique(positions);
    }

    public static List<Pos> pyramidPositions(List<Integer> origin, int size, boolean filled) {
        int height = size;
        List<Pos> positions = new ArrayList<>();
        int x0 = origin.get(0);
        int y0 = origin.get(1);
        int z0 = origin.get(2);
        for (int y = 0; y <= height; y++) {
            size -= 1;
            for (int x = 0; x <= size; x++) {
                for (int z = 0; z <= size; z++) {
                    if ((filled && z <= size && x <= size) || z == size || x == size) {
                        positions.add(new Pos(x0 + x, y0 + y, z0 + z));
                        positions.add(new Pos(x0 - x, y0 + y, z0 + z));
                        positions.add(new Pos(x0 + x, y0 + y, z0 - z));
                        positions.add(new Pos(x0 - x, y0 + y, z0 - z));
                    }
                }
            }
        }
        return unique(positions);
    }

    public static int[] rotateOffset(int dx, int dy, int dz, String axis, int degrees) {
        int turns = Math.floorMod(degrees / 90, 4);
        for (int i = 0; i < turns; i++) {
            if ("y".equals(axis)) {
                int next = -dz;
                dz = dx;
                dx = next;
            } else if ("x".equals(axis)) {
                int next = -dz;
                dz = dy;
                dy = next;
            } else {
                int next = -dy;
                dy = dx;
                dx = next;
            }
        }
        return new int[] {dx, dy, dz};
    }

    public static int[] flipOffset(int dx, int dy, int dz, int[] direction) {
        if (direction[0] != 0) {
            dx = -dx;
        }
        if (direction[1] != 0) {
            dy = -dy;
        }
        if (direction[2] != 0) {
            dz = -dz;
        }
        return new int[] {dx, dy, dz};
    }

    public static List<Double> parseRadii(String token, int count) {
        String[] parts = token.split(",");
        List<Double> values = new ArrayList<>();
        try {
            for (String part : parts) {
                values.add(Double.parseDouble(part));
            }
        } catch (NumberFormatException error) {
            return null;
        }
        if (values.size() == 1 && count > 1) {
            List<Double> repeated = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                repeated.add(values.get(0));
            }
            return repeated;
        }
        return values.size() == count ? values : null;
    }

    public static String playerKey(String player) {
        return player == null || player.isBlank() ? "local" : player;
    }

    private static void splitFlags(List<String> tokens, ParsedCommand parsed) {
        for (String token : tokens) {
            if (token.length() >= 2 && token.charAt(0) == '-' && token.substring(1).chars().allMatch(Character::isLetter)) {
                for (char flag : token.substring(1).toLowerCase(Locale.ROOT).toCharArray()) {
                    parsed.flags.add(String.valueOf(flag));
                }
                continue;
            }
            parsed.args.add(token);
        }
    }

    private static List<Pos> unique(List<Pos> positions) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        List<Pos> unique = new ArrayList<>();
        for (Pos pos : positions) {
            if (seen.add(pos.key())) {
                unique.add(pos);
            }
        }
        return unique;
    }

    private static int clampY(int y) {
        return Math.min(Math.max(y, WORLD_MIN_Y), WORLD_MAX_Y);
    }

    @SuppressWarnings("unchecked")
    private static List<Integer>[] pair(List<Integer> first, List<Integer> second) {
        return new List[] {first, second};
    }

    public static class ParsedCommand {
        public String op = "";
        public final Set<String> flags = new LinkedHashSet<>();
        public final List<String> args = new ArrayList<>();
    }
}
