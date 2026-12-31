package wadrix.activitylog.logging;

import com.mojang.brigadier.ParseResults;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import wadrix.activitylog.events.BlockLogger;

public final class CommandAudit {
    private static final int MAX_RECORDED_CHANGES = 200000;
    private static final Set<String> EDIT_COMMANDS = Set.of(
        "fill", "setblock", "clone", "place", "structure", "function",
        "set", "replace", "walls", "faces", "overlay", "naturalize",
        "move", "stack", "smooth", "deform", "forest", "flora",
        "drain", "fixwater", "fixlava", "snow", "thaw", "green",
        "pumpkins", "cyl", "hcyl", "sphere", "hsphere", "pyramid", "hpyramid",
        "line", "curve", "paste", "cut", "undo", "redo", "regen"
    );

    private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Capture> CAPTURE = new ThreadLocal<>();

    private CommandAudit() {}

    public static void before(ParseResults<CommandSourceStack> parseResults, String command) {
        int depth = DEPTH.get();
        DEPTH.set(depth + 1);
        if (depth != 0) {
            return;
        }
        flushInteract();
        if (!fullyParsed(parseResults) || !isEditCommand(command)) {
            return;
        }
        CommandSourceStack source = parseResults.getContext().getSource();
        Entity entity = source.getEntity();
        ServerPlayer player = entity instanceof ServerPlayer serverPlayer ? serverPlayer : null;
        CAPTURE.set(new Capture(player, source.getServer(), false));
    }

    public static void after(ParseResults<CommandSourceStack> parseResults, String command) {
        int depth = Math.max(DEPTH.get() - 1, 0);
        DEPTH.set(depth);
        if (depth != 0) {
            return;
        }
        Capture capture = CAPTURE.get();
        if (capture != null && capture.interact) {
            flushInteract();
            capture = null;
        } else {
            CAPTURE.remove();
        }
        if (!fullyParsed(parseResults)) {
            return;
        }
        logCommand(parseResults.getContext().getSource(), command);
        if (capture != null) {
            capture.flush();
        }
    }

    public static boolean beginInteract(ServerPlayer player) {
        if (player == null) {
            return false;
        }
        Capture existing = CAPTURE.get();
        if (existing != null && !existing.interact) {
            return false;
        }
        flushInteract();
        CAPTURE.set(new Capture(player, player.getServer(), true));
        return true;
    }

    public static void endInteract() {
        flushInteract();
    }

    public static void flushInteract() {
        Capture capture = CAPTURE.get();
        if (capture == null || !capture.interact) {
            return;
        }
        CAPTURE.remove();
        capture.flush();
    }

    public static void record(LevelChunk chunk, BlockPos pos, BlockState previous, BlockState next) {
        Capture capture = CAPTURE.get();
        if (capture == null || chunk == null || previous == null || next == null) {
            return;
        }
        if (chunk.getLevel() == null || chunk.getLevel().isClientSide()) {
            return;
        }
        capture.add(pos, previous, next);
    }

    private static void logCommand(CommandSourceStack source, String command) {
        if (source == null || command == null) {
            return;
        }
        Entity entity = source.getEntity();
        if (entity instanceof ServerPlayer player) {
            rememberSelectionCommand(player, command);
            LogManager.log(player, LogTypes.COMMANDS, describePlayerCommand(player, command));
            return;
        }
        LogManager.logServer(source.getServer(), command, LogTypes.CONSOLE);
    }

    static String describePlayerCommand(ServerPlayer player, String command) {
        StringBuilder message = new StringBuilder(command == null ? "" : command.trim());
        message.append(" | at ").append(SelectionTracker.shortPos(player.blockPosition()));
        message.append(" | dir ").append(SelectionTracker.facing(player));
        String schematic = schematicName(command);
        if (schematic != null) {
            message.append(" | schem ").append(schematic);
        }
        message.append(SelectionTracker.suffix(player));
        return message.toString();
    }

    static void rememberSelectionCommand(ServerPlayer player, String command) {
        String normalized = normalizeHeadAndArgs(command);
        if (normalized.isEmpty()) {
            return;
        }
        String[] parts = normalized.split("\\s+");
        String head = parts[0];
        if (head.equals("pos1") || head.equals("pos2") || head.equals("hpos1") || head.equals("hpos2")) {
            BlockPos pos = selectionFromCommand(player, head, parts);
            if (head.endsWith("pos1")) {
                SelectionTracker.setPos1(player, pos);
            } else {
                SelectionTracker.setPos2(player, pos);
            }
            return;
        }
        SelectionTracker.applySelectionCommand(player, parts);
    }

    private static BlockPos selectionFromCommand(ServerPlayer player, String head, String[] parts) {
        if (parts.length >= 4) {
            Integer x = parseCoord(parts[1], player.blockPosition().getX());
            Integer y = parseCoord(parts[2], player.blockPosition().getY());
            Integer z = parseCoord(parts[3], player.blockPosition().getZ());
            if (x != null && y != null && z != null) {
                return new BlockPos(x, y, z);
            }
        }
        if (head.startsWith("hpos")) {
            return SelectionTracker.lookedBlock(player);
        }
        return player.blockPosition();
    }

    private static Integer parseCoord(String token, int origin) {
        if (token == null || token.isEmpty() || token.startsWith("^")) {
            return null;
        }
        try {
            if (token.charAt(0) == '~') {
                if (token.length() == 1) {
                    return origin;
                }
                return origin + Integer.parseInt(token.substring(1));
            }
            return Integer.parseInt(token);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static String schematicName(String command) {
        if (command == null) {
            return null;
        }
        String trimmed = command.trim();
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1).trim();
        }
        if (trimmed.isEmpty()) {
            return null;
        }
        String[] parts = trimmed.split("\\s+");
        String head = parts[0].toLowerCase(Locale.ROOT);
        if (head.contains(":")) {
            head = head.substring(head.indexOf(':') + 1);
        }
        if (!(head.equals("schem") || head.equals("schematic") || head.equals("scheme"))) {
            return null;
        }
        if (parts.length < 3 || !parts[1].equalsIgnoreCase("load")) {
            return null;
        }
        for (int index = 2; index < parts.length; index++) {
            if (!parts[index].startsWith("-")) {
                return parts[index].replace("\"", "").replaceAll("^[/\\\\]+", "");
            }
        }
        return null;
    }

    private static String normalizeHeadAndArgs(String command) {
        if (command == null) {
            return "";
        }
        String trimmed = command.trim();
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1).trim();
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    static boolean fullyParsed(ParseResults<CommandSourceStack> parseResults) {
        return parseResults != null
            && parseResults.getContext() != null
            && parseResults.getExceptions().isEmpty()
            && !parseResults.getReader().canRead();
    }

    static boolean isEditCommand(String command) {
        if (command == null) {
            return false;
        }
        String trimmed = command.trim();
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1).trim();
        }
        if (trimmed.isEmpty()) {
            return false;
        }
        String head = trimmed.split("\\s+")[0].toLowerCase(Locale.ROOT);
        if (head.contains(":")) {
            head = head.substring(head.indexOf(':') + 1);
        }
        return EDIT_COMMANDS.contains(head);
    }

    private static final class Capture {
        private final ServerPlayer player;
        private final net.minecraft.server.MinecraftServer server;
        private final boolean interact;
        private final Map<BlockPos, Change> changes = new LinkedHashMap<>();
        private boolean truncated;

        private Capture(ServerPlayer player, net.minecraft.server.MinecraftServer server, boolean interact) {
            this.player = player;
            this.server = server;
            this.interact = interact;
        }

        private void add(BlockPos pos, BlockState previous, BlockState next) {
            if (previous.equals(next)) {
                return;
            }
            BlockPos key = pos.immutable();
            Change existing = this.changes.get(key);
            if (existing != null) {
                existing.next = next;
                return;
            }
            if (this.changes.size() >= MAX_RECORDED_CHANGES) {
                this.truncated = true;
                return;
            }
            this.changes.put(key, new Change(previous, next));
        }

        private void flush() {
            List<Map.Entry<BlockPos, Change>> snapshot = new ArrayList<>(this.changes.entrySet());
            for (Map.Entry<BlockPos, Change> entry : snapshot) {
                Change change = entry.getValue();
                if (change.previous.equals(change.next)) {
                    continue;
                }
                if (this.player != null) {
                    BlockLogger.logChanged(this.player, entry.getKey(), change.previous, change.next);
                } else {
                    BlockLogger.logChanged(this.server, entry.getKey(), change.previous, change.next);
                }
            }
            if (this.truncated) {
                String message = "activitylog: block change log truncated at " + MAX_RECORDED_CHANGES;
                if (this.player != null) {
                    LogManager.log(this.player, LogTypes.COMMANDS, message);
                } else {
                    LogManager.logServer(this.server, message, LogTypes.CONSOLE);
                }
            }
        }
    }

    private static final class Change {
        private final BlockState previous;
        private BlockState next;

        private Change(BlockState previous, BlockState next) {
            this.previous = previous;
            this.next = next;
        }
    }
}
