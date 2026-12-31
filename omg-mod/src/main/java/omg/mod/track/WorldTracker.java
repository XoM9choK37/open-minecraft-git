package omg.mod.track;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import omg.mod.Blocks;
import omg.mod.repo.WorldState;

public final class WorldTracker {
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static final int MAX_FILL_VOLUME = 32768;

    private WorldTracker() {}

    public static ApplyResult applyEvent(WorldState state, LogEvent event) {
        ApplyResult result = new ApplyResult();
        if ("place".equals(event.kind)) {
            String replaced = text(event.extra.get("replaced"));
            if (replaced != null && !replaced.isBlank()) {
                state.rememberReplacedOrigin(event.pos.key(), replaced);
            }
            if (isDuplicate(state, event, event.block)) {
                result.skipped++;
                return result;
            }
            String guessed = replaced != null && !replaced.isBlank()
                ? replaced
                : (state.knownBlock(event.pos.key()) == null ? Blocks.AIR : state.knownBlock(event.pos.key()));
            if (state.write(event.pos.key(), event.block, guessed, true)) {
                result.writes++;
            } else {
                result.skipped++;
            }
            return result;
        }
        if ("break".equals(event.kind)) {
            String replaced = text(event.extra.get("replaced"));
            if (replaced == null || replaced.isBlank()) {
                replaced = Blocks.AIR;
            }
            if (!state.head.containsKey(event.pos.key()) && event.extra.get("replaced") != null) {
                state.originOld.putIfAbsent(event.pos.key(), Blocks.normalize(event.block));
            }
            if (isDuplicate(state, event, Blocks.AIR)) {
                result.skipped++;
                return result;
            }
            String guessed = state.knownBlock(event.pos.key()) == null ? event.block : state.knownBlock(event.pos.key());
            if (state.write(event.pos.key(), replaced, guessed, true)) {
                result.writes++;
            } else {
                result.skipped++;
            }
            return result;
        }
        if ("setblock".equals(event.kind)) {
            String mode = textOr(event.extra.get("mode"), "replace");
            String known = state.knownBlock(event.pos.key());
            if (known == null || ("keep".equals(mode) && !Blocks.isAir(known))) {
                result.skipped++;
                return result;
            }
            boolean wrote = state.write(event.pos.key(), event.block, known, true);
            rememberWrite(state, event, event.pos, Blocks.normalize(event.block));
            if (wrote) {
                result.writes++;
            } else {
                result.skipped++;
            }
            return result;
        }
        if ("fill".equals(event.kind)) {
            return applyFill(state, event);
        }
        if ("clone".equals(event.kind)) {
            return applyClone(state, event);
        }
        if ("worldedit_select".equals(event.kind)) {
            return applySelect(state, event);
        }
        if ("worldedit_brush".equals(event.kind)) {
            return applyBrush(state, event);
        }
        if ("worldedit".equals(event.kind)) {
            return applyWorldEdit(state, event);
        }
        result.skipped++;
        return result;
    }

    public static JsonObject eventRecord(LogEvent event) {
        JsonObject record = new JsonObject();
        record.addProperty("timestamp", stamp(event));
        record.addProperty("kind", event.kind);
        if (event.player == null) {
            record.add("player", JsonNull.INSTANCE);
        } else {
            record.addProperty("player", event.player);
        }
        record.addProperty("raw", event.raw);
        if (event.command == null) {
            record.add("command", JsonNull.INSTANCE);
        } else {
            record.addProperty("command", event.command);
        }
        if (event.block == null) {
            record.add("block", JsonNull.INSTANCE);
        } else {
            record.addProperty("block", event.block);
        }
        if (event.pos == null) {
            record.add("pos", JsonNull.INSTANCE);
        } else {
            JsonArray pos = new JsonArray();
            pos.add(event.pos.x());
            pos.add(event.pos.y());
            pos.add(event.pos.z());
            record.add("pos", pos);
        }
        record.add("extra", extraJson(event.extra));
        record.addProperty("source_file", event.sourceFile);
        return record;
    }

    private static ApplyResult applyFill(WorldState state, LogEvent event) {
        ApplyResult result = new ApplyResult();
        int volume = LogParser.fillVolume(event.extra);
        if (volume > MAX_FILL_VOLUME) {
            String warning = event.raw + " [fill volume " + volume + " exceeds " + MAX_FILL_VOLUME + "]";
            state.warnings.add(warning);
            result.warnings.add(warning);
            result.skipped++;
            return result;
        }
        String mode = textOr(event.extra.get("mode"), "replace");
        if ("strict".equals(mode)) {
            mode = "replace";
        }
        String fillBlock = event.block == null ? Blocks.AIR : event.block;
        String filter = text(event.extra.get("filter"));
        if (filter != null) {
            filter = Blocks.normalize(filter);
        }
        for (Pos pos : LogParser.iterPositions(
            LogParser.i(event.extra, "x1"), LogParser.i(event.extra, "y1"), LogParser.i(event.extra, "z1"),
            LogParser.i(event.extra, "x2"), LogParser.i(event.extra, "y2"), LogParser.i(event.extra, "z2")
        )) {
            String target;
            if (("hollow".equals(mode) || "outline".equals(mode)) && !LogParser.fillShell(pos, event.extra, mode)) {
                if ("hollow".equals(mode)) {
                    target = Blocks.AIR;
                } else {
                    result.skipped++;
                    continue;
                }
            } else {
                target = fillBlock;
            }
            String known = state.knownBlock(pos.key());
            if (known == null) {
                result.skipped++;
                continue;
            }
            if ("keep".equals(mode) && !Blocks.isAir(known)) {
                result.skipped++;
                continue;
            }
            if ("replace".equals(mode) && filter != null && !LogParser.fillMatches(known, filter)) {
                result.skipped++;
                continue;
            }
            boolean wrote = state.write(pos.key(), target, known, true);
            rememberWrite(state, event, pos, Blocks.normalize(target));
            if (wrote) {
                result.writes++;
            } else {
                result.skipped++;
            }
        }
        return result;
    }

    private static ApplyResult applyClone(WorldState state, LogEvent event) {
        ApplyResult result = new ApplyResult();
        if (cloneCrossesDimensions(event.extra)) {
            result.skipped++;
            return result;
        }
        int volume = LogParser.fillVolume(event.extra);
        if (volume > MAX_FILL_VOLUME) {
            String warning = event.raw + " [clone volume " + volume + " exceeds " + MAX_FILL_VOLUME + "]";
            state.warnings.add(warning);
            result.warnings.add(warning);
            result.skipped++;
            return result;
        }
        List<Pos> sources = LogParser.iterPositions(
            LogParser.i(event.extra, "x1"), LogParser.i(event.extra, "y1"), LogParser.i(event.extra, "z1"),
            LogParser.i(event.extra, "x2"), LogParser.i(event.extra, "y2"), LogParser.i(event.extra, "z2")
        );
        int minX = Math.min(LogParser.i(event.extra, "x1"), LogParser.i(event.extra, "x2"));
        int minY = Math.min(LogParser.i(event.extra, "y1"), LogParser.i(event.extra, "y2"));
        int minZ = Math.min(LogParser.i(event.extra, "z1"), LogParser.i(event.extra, "z2"));
        Map<String, String> snapshot = new LinkedHashMap<>();
        for (Pos src : sources) {
            snapshot.put(src.key(), state.knownBlock(src.key()));
        }
        String mask = textOr(event.extra.get("mask"), "replace");
        String filter = text(event.extra.get("filter"));
        java.util.Set<String> destKeys = new java.util.HashSet<>();
        for (Pos src : sources) {
            Pos dest = new Pos(
                LogParser.i(event.extra, "dx") + (src.x() - minX),
                LogParser.i(event.extra, "dy") + (src.y() - minY),
                LogParser.i(event.extra, "dz") + (src.z() - minZ)
            );
            destKeys.add(dest.key());
            String block = snapshot.get(src.key());
            if (block == null) {
                result.skipped++;
                continue;
            }
            if ("masked".equals(mask) && Blocks.isAir(block)) {
                result.skipped++;
                continue;
            }
            if ("filtered".equals(mask) && filter != null && !LogParser.fillMatches(block, filter)) {
                result.skipped++;
                continue;
            }
            String knownDest = state.knownBlock(dest.key());
            if (knownDest == null) {
                result.skipped++;
                continue;
            }
            if (state.write(dest.key(), block, knownDest, true)) {
                result.writes++;
            } else {
                result.skipped++;
            }
            rememberWrite(state, event, dest, Blocks.normalize(block));
        }
        if ("move".equals(text(event.extra.get("mode")))) {
            for (Pos src : sources) {
                String block = snapshot.get(src.key());
                if (block == null) {
                    continue;
                }
                if ("masked".equals(mask) && Blocks.isAir(block)) {
                    continue;
                }
                if ("filtered".equals(mask) && filter != null && !LogParser.fillMatches(block, filter)) {
                    continue;
                }
                if (destKeys.contains(src.key())) {
                    continue;
                }
                String knownSrc = state.knownBlock(src.key());
                if (knownSrc == null) {
                    result.skipped++;
                    continue;
                }
                if (state.write(src.key(), Blocks.AIR, knownSrc, true)) {
                    result.writes++;
                } else {
                    result.skipped++;
                }
                rememberWrite(state, event, src, Blocks.AIR);
            }
        }
        return result;
    }

    private static ApplyResult applySelect(WorldState state, LogEvent event) {
        ApplyResult result = new ApplyResult();
        JsonObject session = session(state, event);
        if (event.pos == null) {
            result.skipped++;
            return result;
        }
        String which = text(event.extra.get("which"));
        if ("pos1".equals(which)) {
            session.add("pos1", ints(event.pos.x(), event.pos.y(), event.pos.z()));
        } else if ("pos2".equals(which)) {
            session.add("pos2", ints(event.pos.x(), event.pos.y(), event.pos.z()));
        }
        session.addProperty("complete", hasPos(session, "pos1") && hasPos(session, "pos2"));
        result.skipped++;
        return result;
    }

    private static ApplyResult applyBrush(WorldState state, LogEvent event) {
        ApplyResult result = new ApplyResult();
        JsonObject session = session(state, event);
        if (event.extra.get("item") != null) {
            session.addProperty("brush_item", text(event.extra.get("item")));
        }
        if (event.pos != null) {
            session.add("brush_target", ints(event.pos.x(), event.pos.y(), event.pos.z()));
        }
        result.skipped++;
        return result;
    }

    private static ApplyResult applyWorldEdit(WorldState state, LogEvent event) {
        ApplyResult result = new ApplyResult();
        JsonObject session = session(state, event);
        WorldEditMath.ParsedCommand parsed = WorldEditMath.parse(event.command == null ? "" : event.command);
        String op = parsed.op;
        List<String> args = parsed.args;
        List<Integer> playerPos = LogParser.ints(event.extra.get("player_pos"));
        if (playerPos == null) {
            playerPos = jsonInts(session.get("player_pos"));
        }
        String facing = text(event.extra.get("dir"));
        if (facing == null) {
            facing = jsonText(session, "facing");
        }
        if (SetOps.POS.contains(op)) {
            JsonElement logged = event.extra.get(op.endsWith("pos1") ? "pos1" : "pos2") instanceof List<?> list
                ? intsFromList(list)
                : null;
            List<Integer> chosen = logged != null ? jsonInts(logged) : WorldEditMath.parsePosition(args, playerPos);
            if (chosen != null) {
                session.add(op.endsWith("pos1") ? "pos1" : "pos2", ints(chosen));
                session.addProperty("complete", hasPos(session, "pos1") && hasPos(session, "pos2"));
            }
            result.skipped++;
            return result;
        }
        if (WorldEditMath.SELECTION_OPS.contains(op)) {
            applySelectionOp(session, op, args, parsed.flags, facing);
            result.skipped++;
            return result;
        }
        if ("br".equals(op) || "brush".equals(op)) {
            if (args.isEmpty() || SetOps.NONE.contains(args.get(0).toLowerCase(Locale.ROOT))) {
                session.add("brush", JsonNull.INSTANCE);
            } else {
                session.addProperty("brush", String.join(" ", args));
            }
            result.skipped++;
            return result;
        }
        if ("mask".equals(op)) {
            if (args.isEmpty() || SetOps.CLEAR.contains(args.get(0).toLowerCase(Locale.ROOT))) {
                session.add("mask", JsonNull.INSTANCE);
            } else {
                session.addProperty("mask", String.join(" ", args));
            }
            result.skipped++;
            return result;
        }
        if (SetOps.SCHEM.contains(op)) {
            if (!args.isEmpty() && "load".equalsIgnoreCase(args.get(0))) {
                JsonObject clipboard = new JsonObject();
                clipboard.addProperty("complete", false);
                clipboard.add("blocks", new JsonObject());
                clipboard.add("origin", playerPos == null ? JsonNull.INSTANCE : ints(playerPos));
                session.add("clipboard", clipboard);
            }
            result.skipped++;
            return result;
        }
        if ("clearclipboard".equals(op)) {
            session.add("clipboard", JsonNull.INSTANCE);
            result.skipped++;
            return result;
        }
        if (WorldEditMath.NAV_OPS.contains(op) || !WorldEditMath.EDIT_OPS.contains(op) || "undo".equals(op) || "redo".equals(op)) {
            result.skipped++;
            return result;
        }
        if ("rotate".equals(op) || "flip".equals(op)) {
            transformClipboard(session, op, args, facing);
            result.skipped++;
            return result;
        }
        if ("copy".equals(op)) {
            copySelection(state, session);
            result.skipped++;
            return result;
        }
        if ("cut".equals(op)) {
            copySelection(state, session);
            String leave = args.isEmpty() ? Blocks.AIR : WorldEditMath.parseSimpleBlock(args.get(0));
            return fillSelection(state, event, session, leave == null ? Blocks.AIR : leave, result);
        }
        if ("paste".equals(op)) {
            return pasteClipboard(state, event, session, parsed.flags, playerPos, result);
        }
        if (SetOps.REGION.contains(op)) {
            return applyRegion(state, event, session, op, args, result);
        }
        if (SetOps.SHAPE.contains(op)) {
            return applyShape(state, event, session, op, args, parsed.flags, playerPos, result);
        }
        if ("stack".equals(op) || "move".equals(op)) {
            return applyStackOrMove(state, event, session, op, args, parsed.flags, facing, result);
        }
        result.skipped++;
        return result;
    }

    private static void applySelectionOp(JsonObject session, String op, List<String> args, java.util.Set<String> flags, String facing) {
        if ("wand".equals(op)) {
            return;
        }
        if ("toggleplace".equals(op)) {
            session.addProperty("place_at_pos1", !bool(session, "place_at_pos1"));
            return;
        }
        if ("desel".equals(op) || ("sel".equals(op) && !args.isEmpty() && SetOps.NONE.contains(args.get(0).toLowerCase(Locale.ROOT)))) {
            session.add("pos1", JsonNull.INSTANCE);
            session.add("pos2", JsonNull.INSTANCE);
            session.addProperty("complete", false);
            return;
        }
        if ("sel".equals(op)) {
            session.addProperty(
                "complete",
                hasPos(session, "pos1") && hasPos(session, "pos2")
                    && (args.isEmpty() || SetOps.SetOfCuboid(args.get(0)))
            );
            return;
        }
        if (!hasPos(session, "pos1") || !hasPos(session, "pos2")) {
            session.addProperty("complete", false);
            return;
        }
        List<Integer> pos1 = jsonInts(session.get("pos1"));
        List<Integer> pos2 = jsonInts(session.get("pos2"));
        if ("expand".equals(op) && !args.isEmpty() && "vert".equalsIgnoreCase(args.get(0))) {
            List<Integer>[] next = WorldEditMath.expandVert(pos1, pos2);
            session.add("pos1", ints(next[0]));
            session.add("pos2", ints(next[1]));
            session.addProperty("complete", true);
            return;
        }
        if ("outset".equals(op) || "inset".equals(op)) {
            if (args.isEmpty()) {
                session.addProperty("complete", false);
                return;
            }
            int amount = Integer.parseInt(args.get(0));
            List<int[]> directions = new ArrayList<>();
            if (!flags.contains("v")) {
                directions.add(new int[] {1, 0, 0});
                directions.add(new int[] {-1, 0, 0});
                directions.add(new int[] {0, 0, 1});
                directions.add(new int[] {0, 0, -1});
            }
            if (!flags.contains("h")) {
                directions.add(new int[] {0, 1, 0});
                directions.add(new int[] {0, -1, 0});
            }
            for (int[] direction : directions) {
                int[] change = new int[] {amount * direction[0], amount * direction[1], amount * direction[2]};
                List<Integer>[] next = "outset".equals(op)
                    ? WorldEditMath.expandSelection(pos1, pos2, change)
                    : WorldEditMath.contractSelection(pos1, pos2, change);
                pos1 = next[0];
                pos2 = next[1];
            }
            session.add("pos1", ints(pos1));
            session.add("pos2", ints(pos2));
            session.addProperty("complete", true);
            return;
        }
        if (args.isEmpty()) {
            session.addProperty("complete", false);
            return;
        }
        int amount;
        try {
            amount = Integer.parseInt(args.get(0));
        } catch (NumberFormatException error) {
            session.addProperty("complete", false);
            return;
        }
        int reverse = 0;
        String directionToken = null;
        if (args.size() >= 2 && args.get(1).replaceFirst("^-", "").chars().allMatch(Character::isDigit) && !args.get(1).isEmpty()) {
            reverse = Integer.parseInt(args.get(1));
            directionToken = args.size() >= 3 ? args.get(2) : null;
        } else if (args.size() >= 2) {
            directionToken = args.get(1);
        }
        List<int[]> directions = WorldEditMath.resolveDirections(directionToken, facing);
        if (directions == null) {
            session.addProperty("complete", false);
            return;
        }
        for (int[] direction : directions) {
            int[] change = new int[] {amount * direction[0], amount * direction[1], amount * direction[2]};
            if ("expand".equals(op)) {
                List<Integer>[] next = WorldEditMath.expandSelection(pos1, pos2, change);
                pos1 = next[0];
                pos2 = next[1];
                if (reverse != 0) {
                    int[] opposite = new int[] {-reverse * direction[0], -reverse * direction[1], -reverse * direction[2]};
                    next = WorldEditMath.expandSelection(pos1, pos2, opposite);
                    pos1 = next[0];
                    pos2 = next[1];
                }
            } else if ("contract".equals(op)) {
                List<Integer>[] next = WorldEditMath.contractSelection(pos1, pos2, change);
                pos1 = next[0];
                pos2 = next[1];
                if (reverse != 0) {
                    int[] opposite = new int[] {-reverse * direction[0], -reverse * direction[1], -reverse * direction[2]};
                    next = WorldEditMath.contractSelection(pos1, pos2, opposite);
                    pos1 = next[0];
                    pos2 = next[1];
                }
            } else {
                List<Integer>[] next = WorldEditMath.shiftSelection(pos1, pos2, change);
                pos1 = next[0];
                pos2 = next[1];
            }
        }
        session.add("pos1", ints(pos1));
        session.add("pos2", ints(pos2));
        session.addProperty("complete", true);
    }

    private static ApplyResult fillSelection(WorldState state, LogEvent event, JsonObject session, String block, ApplyResult result) {
        if (!selectionReady(session)) {
            result.skipped++;
            return result;
        }
        List<Integer> pos1 = jsonInts(session.get("pos1"));
        List<Integer> pos2 = jsonInts(session.get("pos2"));
        if (warnVolume(state, event, WorldEditMath.cuboidVolume(pos1, pos2), result)) {
            return result;
        }
        for (Pos pos : WorldEditMath.iterCuboid(pos1, pos2)) {
            weWrite(state, event, pos, block, result);
        }
        return result;
    }

    private static ApplyResult applyRegion(WorldState state, LogEvent event, JsonObject session, String op, List<String> args, ApplyResult result) {
        if (!selectionReady(session)) {
            result.skipped++;
            return result;
        }
        List<Integer> pos1 = jsonInts(session.get("pos1"));
        List<Integer> pos2 = jsonInts(session.get("pos2"));
        if (warnVolume(state, event, WorldEditMath.cuboidVolume(pos1, pos2), result)) {
            return result;
        }
        if ("replace".equals(op)) {
            String source;
            String target;
            if (args.size() == 1) {
                source = null;
                target = WorldEditMath.parseSimpleBlock(args.get(0));
            } else if (args.size() >= 2) {
                source = WorldEditMath.parseSimpleBlock(args.get(0));
                target = WorldEditMath.parseSimpleBlock(args.get(1));
            } else {
                result.skipped++;
                return result;
            }
            if (target == null) {
                result.skipped++;
                return result;
            }
            for (Pos pos : WorldEditMath.iterCuboid(pos1, pos2)) {
                String known = state.knownBlock(pos.key());
                if (known == null) {
                    result.skipped++;
                    continue;
                }
                if (source == null) {
                    if (Blocks.isAir(known)) {
                        result.skipped++;
                        continue;
                    }
                } else if (!LogParser.fillMatches(known, source)) {
                    result.skipped++;
                    continue;
                }
                weWrite(state, event, pos, target, result);
            }
            return result;
        }
        String target = WorldEditMath.parseSimpleBlock(args.isEmpty() ? null : args.get(0));
        if (target == null) {
            result.skipped++;
            return result;
        }
        for (Pos pos : WorldEditMath.iterCuboid(pos1, pos2)) {
            if ("walls".equals(op) && !WorldEditMath.isWall(pos, pos1, pos2)) {
                result.skipped++;
                continue;
            }
            if ("faces".equals(op) && !WorldEditMath.isFace(pos, pos1, pos2)) {
                result.skipped++;
                continue;
            }
            weWrite(state, event, pos, target, result);
        }
        return result;
    }

    private static ApplyResult applyShape(
        WorldState state,
        LogEvent event,
        JsonObject session,
        String op,
        List<String> args,
        java.util.Set<String> flags,
        List<Integer> playerPos,
        ApplyResult result
    ) {
        List<Integer> origin = placementOrigin(session, playerPos);
        if (origin == null || args.isEmpty()) {
            result.skipped++;
            return result;
        }
        String block = WorldEditMath.parseSimpleBlock(args.get(0));
        if (block == null) {
            result.skipped++;
            return result;
        }
        List<Pos> positions;
        if ("cyl".equals(op) || "hcyl".equals(op)) {
            if (args.size() < 2) {
                result.skipped++;
                return result;
            }
            List<Double> radii = WorldEditMath.parseRadii(args.get(1), args.get(1).contains(",") ? 2 : 1);
            if (radii == null) {
                result.skipped++;
                return result;
            }
            if (radii.size() == 1) {
                radii = List.of(radii.get(0), radii.get(0));
            }
            int height = args.size() >= 3 ? Integer.parseInt(args.get(2)) : 1;
            boolean filled = "cyl".equals(op) && !flags.contains("h");
            positions = WorldEditMath.cylinderPositions(origin, radii.get(0), radii.get(1), height, filled);
        } else if ("sphere".equals(op) || "hsphere".equals(op)) {
            if (args.size() < 2) {
                result.skipped++;
                return result;
            }
            List<Double> radii = WorldEditMath.parseRadii(args.get(1), args.get(1).contains(",") ? 3 : 1);
            if (radii == null) {
                result.skipped++;
                return result;
            }
            if (radii.size() == 1) {
                radii = List.of(radii.get(0), radii.get(0), radii.get(0));
            }
            List<Integer> center = new ArrayList<>(origin);
            if (flags.contains("r")) {
                center.set(1, center.get(1) + radii.get(1).intValue());
            }
            boolean filled = "sphere".equals(op) && !flags.contains("h");
            positions = WorldEditMath.spherePositions(center, radii.get(0), radii.get(1), radii.get(2), filled);
        } else {
            if (args.size() < 2) {
                result.skipped++;
                return result;
            }
            boolean filled = "pyramid".equals(op) && !flags.contains("h");
            positions = WorldEditMath.pyramidPositions(origin, Integer.parseInt(args.get(1)), filled);
        }
        if (warnVolume(state, event, positions.size(), result)) {
            return result;
        }
        for (Pos pos : positions) {
            weWrite(state, event, pos, block, result);
        }
        return result;
    }

    private static void copySelection(WorldState state, JsonObject session) {
        if (!selectionReady(session)) {
            JsonObject clipboard = new JsonObject();
            clipboard.addProperty("complete", false);
            clipboard.add("blocks", new JsonObject());
            clipboard.add("origin", session.has("player_pos") ? session.get("player_pos") : JsonNull.INSTANCE);
            session.add("clipboard", clipboard);
            return;
        }
        List<Integer> origin = placementOrigin(session, jsonInts(session.get("player_pos")));
        if (origin == null) {
            JsonObject clipboard = new JsonObject();
            clipboard.addProperty("complete", false);
            clipboard.add("blocks", new JsonObject());
            clipboard.add("origin", JsonNull.INSTANCE);
            session.add("clipboard", clipboard);
            return;
        }
        JsonObject blocks = new JsonObject();
        boolean complete = true;
        for (Pos pos : WorldEditMath.iterCuboid(jsonInts(session.get("pos1")), jsonInts(session.get("pos2")))) {
            String known = state.knownBlock(pos.key());
            if (known == null) {
                complete = false;
                continue;
            }
            blocks.addProperty((pos.x() - origin.get(0)) + "," + (pos.y() - origin.get(1)) + "," + (pos.z() - origin.get(2)), known);
        }
        JsonObject clipboard = new JsonObject();
        clipboard.addProperty("complete", complete);
        clipboard.add("blocks", blocks);
        clipboard.add("origin", ints(origin));
        session.add("clipboard", clipboard);
    }

    private static void transformClipboard(JsonObject session, String op, List<String> args, String facing) {
        if (!session.has("clipboard") || !session.get("clipboard").isJsonObject()) {
            return;
        }
        JsonObject clipboard = session.getAsJsonObject("clipboard");
        if (!clipboard.has("blocks") || !clipboard.get("blocks").isJsonObject() || clipboard.getAsJsonObject("blocks").size() == 0) {
            return;
        }
        JsonObject transformed = new JsonObject();
        JsonObject blocks = clipboard.getAsJsonObject("blocks");
        if ("rotate".equals(op)) {
            int[] angles;
            try {
                angles = new int[] {
                    args.isEmpty() ? 0 : (int) Double.parseDouble(args.get(0)),
                    args.size() > 1 ? (int) Double.parseDouble(args.get(1)) : 0,
                    args.size() > 2 ? (int) Double.parseDouble(args.get(2)) : 0
                };
            } catch (NumberFormatException error) {
                return;
            }
            for (String key : blocks.keySet()) {
                int[] offset = offset(key);
                offset = WorldEditMath.rotateOffset(offset[0], offset[1], offset[2], "y", angles[0]);
                offset = WorldEditMath.rotateOffset(offset[0], offset[1], offset[2], "x", angles[1]);
                offset = WorldEditMath.rotateOffset(offset[0], offset[1], offset[2], "z", angles[2]);
                transformed.add(offset[0] + "," + offset[1] + "," + offset[2], blocks.get(key));
            }
        } else {
            List<int[]> directions = WorldEditMath.resolveDirections(args.isEmpty() ? null : args.get(0), facing);
            if (directions == null) {
                clipboard.addProperty("complete", false);
                return;
            }
            for (String key : blocks.keySet()) {
                int[] offset = offset(key);
                offset = WorldEditMath.flipOffset(offset[0], offset[1], offset[2], directions.get(0));
                transformed.add(offset[0] + "," + offset[1] + "," + offset[2], blocks.get(key));
            }
        }
        clipboard.add("blocks", transformed);
    }

    private static ApplyResult pasteClipboard(
        WorldState state,
        LogEvent event,
        JsonObject session,
        java.util.Set<String> flags,
        List<Integer> playerPos,
        ApplyResult result
    ) {
        if (!session.has("clipboard") || !session.get("clipboard").isJsonObject()) {
            result.skipped++;
            return result;
        }
        JsonObject clipboard = session.getAsJsonObject("clipboard");
        if (!clipboard.has("blocks") || !clipboard.get("blocks").isJsonObject() || clipboard.getAsJsonObject("blocks").size() == 0) {
            result.skipped++;
            return result;
        }
        JsonObject blocks = clipboard.getAsJsonObject("blocks");
        List<Integer> target = flags.contains("o") ? jsonInts(clipboard.get("origin")) : placementOrigin(session, playerPos);
        if (target == null) {
            result.skipped++;
            return result;
        }
        if (warnVolume(state, event, blocks.size(), result)) {
            return result;
        }
        List<Integer> xs = new ArrayList<>();
        List<Integer> ys = new ArrayList<>();
        List<Integer> zs = new ArrayList<>();
        for (String key : blocks.keySet()) {
            int[] offset = offset(key);
            String block = blocks.get(key).getAsString();
            if (flags.contains("a") && Blocks.isAir(block)) {
                result.skipped++;
                continue;
            }
            weWrite(state, event, new Pos(target.get(0) + offset[0], target.get(1) + offset[1], target.get(2) + offset[2]), block, result);
            xs.add(target.get(0) + offset[0]);
            ys.add(target.get(1) + offset[1]);
            zs.add(target.get(2) + offset[2]);
        }
        if (flags.contains("s") && blocks.size() > 0) {
            session.add("pos1", ints(min(xs), min(ys), min(zs)));
            session.add("pos2", ints(max(xs), max(ys), max(zs)));
            session.addProperty("complete", true);
        }
        return result;
    }

    private static ApplyResult applyStackOrMove(
        WorldState state,
        LogEvent event,
        JsonObject session,
        String op,
        List<String> args,
        java.util.Set<String> flags,
        String facing,
        ApplyResult result
    ) {
        if (!selectionReady(session)) {
            result.skipped++;
            return result;
        }
        int count = 1;
        List<String> rest = args;
        if (!args.isEmpty() && isSignedInt(args.get(0))) {
            count = Integer.parseInt(args.get(0));
            rest = args.subList(1, args.size());
        }
        Integer blockDistance = null;
        if (!rest.isEmpty() && isSignedInt(rest.get(0)) && "stack".equals(op)) {
            blockDistance = Integer.parseInt(rest.get(0));
            rest = rest.subList(1, rest.size());
        }
        String directionToken = null;
        if (!rest.isEmpty() && WorldEditMath.parseSimpleBlock(rest.get(0)) == null) {
            directionToken = rest.get(0);
            rest = rest.subList(1, rest.size());
        }
        String leave = Blocks.AIR;
        if (!rest.isEmpty()) {
            String parsed = WorldEditMath.parseSimpleBlock(rest.get(0));
            leave = parsed == null ? Blocks.AIR : parsed;
        }
        List<int[]> directions = WorldEditMath.resolveDirections(directionToken, facing);
        if (directions == null) {
            result.skipped++;
            return result;
        }
        int[] direction = directions.get(0);
        List<Integer> pos1 = jsonInts(session.get("pos1"));
        List<Integer> pos2 = jsonInts(session.get("pos2"));
        int distance = blockDistance != null ? blockDistance : ("move".equals(op) ? 1 : WorldEditMath.offsetScale(pos1, pos2, direction));
        List<Pos> snapshotPos = new ArrayList<>();
        List<String> snapshotBlock = new ArrayList<>();
        for (Pos pos : WorldEditMath.iterCuboid(pos1, pos2)) {
            String known = state.knownBlock(pos.key());
            if (known == null) {
                result.skipped++;
                return result;
            }
            snapshotPos.add(pos);
            snapshotBlock.add(known);
        }
        if ("move".equals(op)) {
            int[] shift = new int[] {direction[0] * distance * count, direction[1] * distance * count, direction[2] * distance * count};
            List<Pos> movedPos = new ArrayList<>();
            List<String> movedBlock = new ArrayList<>();
            for (int i = 0; i < snapshotPos.size(); i++) {
                if (flags.contains("a") && Blocks.isAir(snapshotBlock.get(i))) {
                    continue;
                }
                Pos pos = snapshotPos.get(i);
                movedPos.add(new Pos(pos.x() + shift[0], pos.y() + shift[1], pos.z() + shift[2]));
                movedBlock.add(snapshotBlock.get(i));
            }
            for (Pos pos : snapshotPos) {
                weWrite(state, event, pos, leave, result);
            }
            for (int i = 0; i < movedPos.size(); i++) {
                weWrite(state, event, movedPos.get(i), movedBlock.get(i), result);
            }
            if (flags.contains("s")) {
                List<Integer>[] next = WorldEditMath.shiftSelection(pos1, pos2, shift);
                session.add("pos1", ints(next[0]));
                session.add("pos2", ints(next[1]));
            }
            return result;
        }
        for (int index = 1; index <= count; index++) {
            int[] shift = new int[] {direction[0] * distance * index, direction[1] * distance * index, direction[2] * distance * index};
            for (int i = 0; i < snapshotPos.size(); i++) {
                if (flags.contains("a") && Blocks.isAir(snapshotBlock.get(i))) {
                    continue;
                }
                Pos pos = snapshotPos.get(i);
                weWrite(state, event, new Pos(pos.x() + shift[0], pos.y() + shift[1], pos.z() + shift[2]), snapshotBlock.get(i), result);
            }
        }
        if (flags.contains("s")) {
            int[] last = new int[] {direction[0] * distance * count, direction[1] * distance * count, direction[2] * distance * count};
            List<Integer>[] next = WorldEditMath.shiftSelection(pos1, pos2, last);
            session.add("pos1", ints(next[0]));
            session.add("pos2", ints(next[1]));
        }
        return result;
    }

    private static JsonObject session(WorldState state, LogEvent event) {
        String key = WorldEditMath.playerKey(event.player);
        JsonObject session = state.weSessions.get(key);
        if (session == null) {
            session = new JsonObject();
            session.add("pos1", JsonNull.INSTANCE);
            session.add("pos2", JsonNull.INSTANCE);
            session.addProperty("complete", false);
            session.addProperty("place_at_pos1", false);
            session.add("facing", JsonNull.INSTANCE);
            session.add("clipboard", JsonNull.INSTANCE);
            session.add("brush", JsonNull.INSTANCE);
            session.add("mask", JsonNull.INSTANCE);
            state.weSessions.put(key, session);
        }
        if (event.extra.get("dir") != null) {
            session.addProperty("facing", text(event.extra.get("dir")));
        }
        if (event.extra.get("player_pos") != null) {
            session.add("player_pos", ints(LogParser.ints(event.extra.get("player_pos"))));
        }
        if (!bool(session, "complete") && event.extra.get("pos1") != null && event.extra.get("pos2") != null) {
            session.add("pos1", ints(LogParser.ints(event.extra.get("pos1"))));
            session.add("pos2", ints(LogParser.ints(event.extra.get("pos2"))));
            session.addProperty("complete", true);
        }
        return session;
    }

    private static void weWrite(WorldState state, LogEvent event, Pos pos, String block, ApplyResult result) {
        String known = state.knownBlock(pos.key());
        if (known == null) {
            result.skipped++;
            return;
        }
        boolean wrote = state.write(pos.key(), block, known, true);
        rememberWrite(state, event, pos, Blocks.normalize(block));
        if (wrote) {
            result.writes++;
        } else {
            result.skipped++;
        }
    }

    private static boolean warnVolume(WorldState state, LogEvent event, int volume, ApplyResult result) {
        if (volume <= WorldEditMath.MAX_WE_VOLUME) {
            return false;
        }
        String warning = event.raw + " [WorldEdit volume " + volume + " exceeds " + WorldEditMath.MAX_WE_VOLUME + "]";
        state.warnings.add(warning);
        result.warnings.add(warning);
        result.skipped++;
        return true;
    }

    private static void rememberWrite(WorldState state, LogEvent event, Pos pos, String block) {
        state.recentCommandWrites.add(new String[] {stamp(event), pos.key(), block});
        if (state.recentCommandWrites.size() > 5000) {
            state.recentCommandWrites.subList(0, state.recentCommandWrites.size() - 2500).clear();
        }
    }

    private static boolean isDuplicate(WorldState state, LogEvent event, String wanted) {
        if (event.pos == null || wanted == null) {
            return false;
        }
        String stamp = stamp(event);
        String key = event.pos.key();
        for (int i = state.recentCommandWrites.size() - 1; i >= 0; i--) {
            String[] write = state.recentCommandWrites.get(i);
            if (write[1].equals(key) && Blocks.equal(write[2], wanted) && write[0].equals(stamp)) {
                return true;
            }
            if (write[0].compareTo(stamp) < 0) {
                break;
            }
        }
        return false;
    }

    private static boolean selectionReady(JsonObject session) {
        return bool(session, "complete") && hasPos(session, "pos1") && hasPos(session, "pos2");
    }

    private static List<Integer> placementOrigin(JsonObject session, List<Integer> playerPos) {
        if (bool(session, "place_at_pos1") && hasPos(session, "pos1")) {
            return jsonInts(session.get("pos1"));
        }
        return playerPos == null ? null : new ArrayList<>(playerPos);
    }

    private static boolean cloneCrossesDimensions(Map<String, Object> extra) {
        String source = text(extra.get("source_dimension"));
        String target = text(extra.get("target_dimension"));
        if (source == null || target == null) {
            return false;
        }
        return !dimension(source).equals(dimension(target));
    }

    private static String dimension(String value) {
        int cut = value.lastIndexOf(':');
        return cut < 0 ? value : value.substring(cut + 1);
    }

    private static String stamp(LogEvent event) {
        if (event.timestamp == null) {
            return "";
        }
        String base = event.timestamp.format(STAMP);
        if (event.timestamp.getNano() == 0) {
            return event.timestamp.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        }
        return base + "000";
    }

    private static JsonObject extraJson(Map<String, Object> extra) {
        JsonObject object = new JsonObject();
        for (Map.Entry<String, Object> entry : extra.entrySet()) {
            object.add(entry.getKey(), valueJson(entry.getValue()));
        }
        return object;
    }

    private static JsonElement valueJson(Object value) {
        if (value == null) {
            return JsonNull.INSTANCE;
        }
        if (value instanceof Number number) {
            return new JsonPrimitive(number);
        }
        if (value instanceof Boolean flag) {
            return new JsonPrimitive(flag);
        }
        if (value instanceof List<?> list) {
            JsonArray array = new JsonArray();
            for (Object item : list) {
                array.add(valueJson(item));
            }
            return array;
        }
        return new JsonPrimitive(String.valueOf(value));
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String textOr(Object value, String fallback) {
        String text = text(value);
        return text == null || text.isBlank() ? fallback : text;
    }

    private static String jsonText(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : null;
    }

    private static boolean bool(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() && object.get(key).getAsBoolean();
    }

    private static boolean hasPos(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonArray() && object.getAsJsonArray(key).size() >= 3;
    }

    private static List<Integer> jsonInts(JsonElement element) {
        if (element == null || !element.isJsonArray() || element.getAsJsonArray().size() < 3) {
            return null;
        }
        JsonArray array = element.getAsJsonArray();
        return List.of(array.get(0).getAsInt(), array.get(1).getAsInt(), array.get(2).getAsInt());
    }

    private static JsonArray ints(List<Integer> values) {
        return ints(values.get(0), values.get(1), values.get(2));
    }

    private static JsonArray ints(int x, int y, int z) {
        JsonArray array = new JsonArray();
        array.add(x);
        array.add(y);
        array.add(z);
        return array;
    }

    private static JsonElement intsFromList(List<?> list) {
        if (list.size() < 3) {
            return null;
        }
        JsonArray array = new JsonArray();
        for (int i = 0; i < 3; i++) {
            array.add(((Number) list.get(i)).intValue());
        }
        return array;
    }

    private static int[] offset(String key) {
        String[] parts = key.split(",");
        return new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])};
    }

    private static boolean isSignedInt(String token) {
        return token != null && token.replaceFirst("^-", "").chars().allMatch(Character::isDigit) && !token.isEmpty() && !"-".equals(token);
    }

    private static int min(List<Integer> values) {
        int value = values.get(0);
        for (int item : values) {
            value = Math.min(value, item);
        }
        return value;
    }

    private static int max(List<Integer> values) {
        int value = values.get(0);
        for (int item : values) {
            value = Math.max(value, item);
        }
        return value;
    }

    public static class ApplyResult {
        public int writes;
        public int skipped;
        public final List<String> warnings = new ArrayList<>();
    }

    private static final class SetOps {
        private static final java.util.Set<String> POS = java.util.Set.of("pos1", "pos2", "hpos1", "hpos2");
        private static final java.util.Set<String> NONE = java.util.Set.of("none", "unbind", "desel");
        private static final java.util.Set<String> CLEAR = java.util.Set.of("none", "clear");
        private static final java.util.Set<String> SCHEM = java.util.Set.of("schem", "schematic", "scheme");
        private static final java.util.Set<String> REGION = java.util.Set.of("set", "walls", "faces", "replace");
        private static final java.util.Set<String> SHAPE = java.util.Set.of("cyl", "hcyl", "sphere", "hsphere", "pyramid", "hpyramid");

        private static boolean SetOfCuboid(String value) {
            String lower = value.toLowerCase(Locale.ROOT);
            return "cuboid".equals(lower) || "cube".equals(lower);
        }
    }
}
