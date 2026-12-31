package wadrix.activitylog.logging;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

public final class SelectionTracker {
    private static final Map<UUID, BlockPos> POS1 = new ConcurrentHashMap<>();
    private static final Map<UUID, BlockPos> POS2 = new ConcurrentHashMap<>();

    private SelectionTracker() {}

    public static void clear() {
        POS1.clear();
        POS2.clear();
    }

    public static void setPos1(ServerPlayer player, BlockPos pos) {
        if (player == null || pos == null) {
            return;
        }
        POS1.put(player.getUUID(), pos.immutable());
    }

    public static void setPos2(ServerPlayer player, BlockPos pos) {
        if (player == null || pos == null) {
            return;
        }
        POS2.put(player.getUUID(), pos.immutable());
    }

    public static void clear(ServerPlayer player) {
        if (player == null) {
            return;
        }
        POS1.remove(player.getUUID());
        POS2.remove(player.getUUID());
    }

    public static String facing(ServerPlayer player) {
        if (player == null) {
            return "south";
        }
        float yaw = player.getYRot() % 360.0F;
        if (yaw < 0.0F) {
            yaw += 360.0F;
        }
        if (yaw >= 315.0F || yaw < 45.0F) {
            return "south";
        }
        if (yaw < 135.0F) {
            return "west";
        }
        if (yaw < 225.0F) {
            return "north";
        }
        return "east";
    }

    public static void applySelectionCommand(ServerPlayer player, String[] parts) {
        if (player == null || parts == null || parts.length == 0) {
            return;
        }
        String head = parts[0];
        if (head.equals("desel") || (head.equals("sel") && parts.length > 1 && (parts[1].equals("desel") || parts[1].equals("none")))) {
            clear(player);
            return;
        }
        BlockPos pos1 = POS1.get(player.getUUID());
        BlockPos pos2 = POS2.get(player.getUUID());
        if (pos1 == null || pos2 == null) {
            return;
        }
        if (head.equals("expand") && parts.length > 1 && parts[1].equals("vert")) {
            int minY = player.level().getMinBuildHeight();
            int maxY = player.level().getMaxBuildHeight() - 1;
            if (pos1.getY() <= pos2.getY()) {
                setPos1(player, new BlockPos(pos1.getX(), minY, pos1.getZ()));
                setPos2(player, new BlockPos(pos2.getX(), maxY, pos2.getZ()));
            } else {
                setPos1(player, new BlockPos(pos1.getX(), maxY, pos1.getZ()));
                setPos2(player, new BlockPos(pos2.getX(), minY, pos2.getZ()));
            }
            return;
        }
        if (head.equals("outset") || head.equals("inset")) {
            Integer amount = parseAmount(parts, 1);
            if (amount == null) {
                return;
            }
            boolean horizontalOnly = containsFlag(parts, "-h");
            boolean verticalOnly = containsFlag(parts, "-v");
            int[][] directions = selectionDirections(horizontalOnly, verticalOnly);
            for (int[] direction : directions) {
                BlockPos[] next = head.equals("outset")
                    ? expand(pos1, pos2, direction[0] * amount, direction[1] * amount, direction[2] * amount)
                    : contract(pos1, pos2, direction[0] * amount, direction[1] * amount, direction[2] * amount);
                pos1 = next[0];
                pos2 = next[1];
            }
            setPos1(player, pos1);
            setPos2(player, pos2);
            return;
        }
        if (!(head.equals("expand") || head.equals("contract") || head.equals("shift"))) {
            return;
        }
        Integer amount = parseAmount(parts, 1);
        if (amount == null) {
            return;
        }
        int reverse = 0;
        String directionToken = null;
        if (parts.length >= 3 && isInt(parts[2])) {
            reverse = Integer.parseInt(parts[2]);
            if (parts.length >= 4) {
                directionToken = parts[3];
            }
        } else if (parts.length >= 3) {
            directionToken = parts[2];
        }
        int[] direction = resolveDirection(directionToken, facing(player));
        if (direction == null) {
            return;
        }
        BlockPos[] next;
        if (head.equals("expand")) {
            next = expand(pos1, pos2, direction[0] * amount, direction[1] * amount, direction[2] * amount);
            if (reverse != 0) {
                next = expand(next[0], next[1], -direction[0] * reverse, -direction[1] * reverse, -direction[2] * reverse);
            }
        } else if (head.equals("contract")) {
            next = contract(pos1, pos2, direction[0] * amount, direction[1] * amount, direction[2] * amount);
            if (reverse != 0) {
                next = contract(next[0], next[1], -direction[0] * reverse, -direction[1] * reverse, -direction[2] * reverse);
            }
        } else {
            next = new BlockPos[] {
                pos1.offset(direction[0] * amount, direction[1] * amount, direction[2] * amount),
                pos2.offset(direction[0] * amount, direction[1] * amount, direction[2] * amount)
            };
        }
        int minY = player.level().getMinBuildHeight();
        int maxY = player.level().getMaxBuildHeight() - 1;
        setPos1(player, clampY(next[0], minY, maxY));
        setPos2(player, clampY(next[1], minY, maxY));
    }

    private static Integer parseAmount(String[] parts, int index) {
        if (index >= parts.length || !isInt(parts[index])) {
            return null;
        }
        return Integer.parseInt(parts[index]);
    }

    private static boolean isInt(String token) {
        if (token == null || token.isEmpty()) {
            return false;
        }
        int start = token.charAt(0) == '-' ? 1 : 0;
        if (start == token.length()) {
            return false;
        }
        for (int i = start; i < token.length(); i++) {
            if (!Character.isDigit(token.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean containsFlag(String[] parts, String flag) {
        for (String part : parts) {
            if (part.equals(flag)) {
                return true;
            }
        }
        return false;
    }

    private static int[][] selectionDirections(boolean horizontalOnly, boolean verticalOnly) {
        java.util.ArrayList<int[]> directions = new java.util.ArrayList<>();
        if (!horizontalOnly) {
            directions.add(new int[] {0, 1, 0});
            directions.add(new int[] {0, -1, 0});
        }
        if (!verticalOnly) {
            directions.add(new int[] {1, 0, 0});
            directions.add(new int[] {-1, 0, 0});
            directions.add(new int[] {0, 0, 1});
            directions.add(new int[] {0, 0, -1});
        }
        return directions.toArray(int[][]::new);
    }

    private static int[] resolveDirection(String token, String facing) {
        String name = token == null || token.isEmpty() ? facing : token.toLowerCase();
        if (name.equals("me") || name.equals("forward") || name.equals("f") || name.equals("aim")) {
            name = facing;
        } else if (name.equals("back") || name.equals("b")) {
            name = opposite(facing);
        } else if (name.equals("left") || name.equals("l")) {
            name = leftOf(facing);
        } else if (name.equals("right") || name.equals("r")) {
            name = rightOf(facing);
        }
        return switch (name) {
            case "north", "n" -> new int[] {0, 0, -1};
            case "south", "s" -> new int[] {0, 0, 1};
            case "west", "w" -> new int[] {-1, 0, 0};
            case "east", "e" -> new int[] {1, 0, 0};
            case "up", "u" -> new int[] {0, 1, 0};
            case "down", "d" -> new int[] {0, -1, 0};
            default -> null;
        };
    }

    private static String opposite(String facing) {
        return switch (facing) {
            case "north" -> "south";
            case "south" -> "north";
            case "west" -> "east";
            default -> "west";
        };
    }

    private static String leftOf(String facing) {
        return switch (facing) {
            case "north" -> "west";
            case "west" -> "south";
            case "south" -> "east";
            default -> "north";
        };
    }

    private static String rightOf(String facing) {
        return switch (facing) {
            case "north" -> "east";
            case "east" -> "south";
            case "south" -> "west";
            default -> "north";
        };
    }

    private static BlockPos[] expand(BlockPos pos1, BlockPos pos2, int dx, int dy, int dz) {
        int[] first = {pos1.getX(), pos1.getY(), pos1.getZ()};
        int[] second = {pos2.getX(), pos2.getY(), pos2.getZ()};
        expandAxis(first, second, 0, dx);
        expandAxis(first, second, 1, dy);
        expandAxis(first, second, 2, dz);
        return new BlockPos[] {new BlockPos(first[0], first[1], first[2]), new BlockPos(second[0], second[1], second[2])};
    }

    private static BlockPos[] contract(BlockPos pos1, BlockPos pos2, int dx, int dy, int dz) {
        int[] first = {pos1.getX(), pos1.getY(), pos1.getZ()};
        int[] second = {pos2.getX(), pos2.getY(), pos2.getZ()};
        contractAxis(first, second, 0, dx);
        contractAxis(first, second, 1, dy);
        contractAxis(first, second, 2, dz);
        return new BlockPos[] {new BlockPos(first[0], first[1], first[2]), new BlockPos(second[0], second[1], second[2])};
    }

    private static void expandAxis(int[] first, int[] second, int axis, int delta) {
        if (delta == 0) {
            return;
        }
        if (delta > 0) {
            if (Math.max(first[axis], second[axis]) == first[axis]) {
                first[axis] += delta;
            } else {
                second[axis] += delta;
            }
        } else if (Math.min(first[axis], second[axis]) == first[axis]) {
            first[axis] += delta;
        } else {
            second[axis] += delta;
        }
    }

    private static void contractAxis(int[] first, int[] second, int axis, int delta) {
        if (delta == 0) {
            return;
        }
        if (delta < 0) {
            if (Math.max(first[axis], second[axis]) == first[axis]) {
                first[axis] += delta;
            } else {
                second[axis] += delta;
            }
        } else if (Math.min(first[axis], second[axis]) == first[axis]) {
            first[axis] += delta;
        } else {
            second[axis] += delta;
        }
    }

    private static BlockPos clampY(BlockPos pos, int minY, int maxY) {
        int y = Math.max(minY, Math.min(maxY, pos.getY()));
        return new BlockPos(pos.getX(), y, pos.getZ());
    }

    public static String suffix(ServerPlayer player) {
        if (player == null) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        BlockPos pos1 = POS1.get(player.getUUID());
        BlockPos pos2 = POS2.get(player.getUUID());
        if (pos1 != null) {
            text.append(" | pos1 ").append(shortPos(pos1));
        }
        if (pos2 != null) {
            text.append(" | pos2 ").append(shortPos(pos2));
        }
        return text.toString();
    }

    public static BlockPos lookedBlock(ServerPlayer player) {
        HitResult hit = player.pick(player.blockInteractionRange(), 0.0F, false);
        if (hit instanceof BlockHitResult blockHit && hit.getType() == HitResult.Type.BLOCK) {
            return blockHit.getBlockPos();
        }
        return player.blockPosition();
    }

    public static String shortPos(BlockPos pos) {
        return pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
    }
}
