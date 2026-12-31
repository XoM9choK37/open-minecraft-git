package omg.mod.repo;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;
import omg.mod.Blocks;
import omg.mod.OmgException;
import omg.mod.log.LogIngest;
import omg.mod.schem.SchematicWriter;
import omg.mod.track.LogEvent;
import omg.mod.track.LogParser;
import omg.mod.track.WorldTracker;
import omg.mod.world.WorldApply;

public class Repository {
    public final Store store;
    public final Path worldPath;
    public final Path logsPath;
    public final MinecraftServer server;

    public Repository(Store store, Path worldPath, MinecraftServer server) {
        this.store = store;
        this.worldPath = worldPath;
        this.logsPath = worldPath.resolve("activity_logs");
        this.server = server;
    }

    public static Repository openOrInit(MinecraftServer server, boolean create) {
        Path world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        Path config = world.resolve(".omg").resolve("config.json");
        if (!Files.exists(config)) {
            if (!create) {
                throw new OmgException("OMG repository not found. Run /omg init.");
            }
            try {
                Store.create(world, defaultConfig(server, world));
            } catch (IOException error) {
                throw new OmgException("Cannot initialize OMG: " + error.getMessage());
            }
        }
        return new Repository(Store.open(world), world, server);
    }

    public int ingest() {
        waitForLogs();
        WorldState state = store.loadState();
        state.recentCommandWrites.clear();
        JsonObject cursors = store.loadCursors();
        JsonObject config = store.loadConfig();
        Path minecraftDir = config.has("minecraft_dir") ? Path.of(config.get("minecraft_dir").getAsString()) : null;
        String worldName = config.has("world_name") ? config.get("world_name").getAsString() : worldPath.getFileName().toString();
        LogIngest.Collected collected = LogIngest.collect(logsPath, cursors, worldName, worldPath, minecraftDir);
        List<LogEvent> events = collected.events();
        state.pruneNoise();
        List<JsonObject> records = new ArrayList<>();
        for (int index = 0; index < events.size(); index++) {
            LogEvent event = events.get(index);
            Map<String, String> action = "function".equals(event.kind) ? LogParser.parseOmgAction(event.command) : null;
            if (action != null && "internal".equals(action.get("kind"))) {
                records.add(WorldTracker.eventRecord(event));
                continue;
            }
            if (action != null && missedWorldChanges(state, action, events, index)) {
                state.warnings.add(event.raw + " [world did not change; run /reload and repeat this function]");
                records.add(WorldTracker.eventRecord(event));
                continue;
            }
            if (applyLoggedFunction(state, event)) {
                records.add(WorldTracker.eventRecord(event));
                continue;
            }
            if ("function".equals(event.kind) && LogParser.isOmgRestore(event.command)) {
                records.add(WorldTracker.eventRecord(event));
                continue;
            }
            WorldTracker.applyEvent(state, event);
            records.add(WorldTracker.eventRecord(event));
        }
        store.appendAlf(records);
        store.saveCursors(collected.cursors());
        store.saveState(state);
        return events.size();
    }

    public String status() {
        int ingested = ingest();
        WorldState state = store.loadState();
        String branch = store.currentBranch();
        StringBuilder text = new StringBuilder();
        text.append("HEAD: ").append(store.readHead().isBlank() ? "(no commits)" : store.readHead()).append('\n');
        text.append("Branch: ").append(branch == null ? "(detached)" : branch).append('\n');
        text.append("Repo: ").append(store.repo).append('\n');
        text.append("World: ").append(worldPath.getFileName()).append('\n');
        text.append("Logs: ").append(logsPath).append('\n');
        text.append("New events: ").append(ingested).append('\n');
        text.append("Dirty blocks: ").append(state.dirtyKeys().size()).append('\n');
        text.append("Known touched blocks: ").append(state.current.size());
        String selection = selectionText(state);
        if (selection != null) {
            text.append("\nWorldEdit selection: ").append(selection);
        }
        String brush = brushText(state);
        if (brush != null) {
            text.append("\nWorldEdit brush: ").append(brush);
        }
        if (!state.unsupported.isEmpty()) {
            text.append("\nUnsupported commands: ").append(state.unsupported.size());
        }
        List<String> dirty = state.dirtyKeys();
        if (!dirty.isEmpty()) {
            text.append("\nUncommitted changes:");
            int shown = Math.min(30, dirty.size());
            for (int i = 0; i < shown; i++) {
                String key = dirty.get(i);
                String origin = state.originOld.getOrDefault(key, Blocks.AIR);
                String old = state.head.getOrDefault(key, origin);
                String next = state.current.getOrDefault(key, origin);
                text.append("\n  ").append(key.replace(',', ' ')).append(": ").append(old).append(" -> ").append(next);
            }
            if (dirty.size() > 30) {
                text.append("\n  ... and ").append(dirty.size() - 30).append(" more");
            }
        }
        int warningStart = Math.max(0, state.warnings.size() - 10);
        if (warningStart < state.warnings.size()) {
            text.append("\nWarnings:");
            for (int i = warningStart; i < state.warnings.size(); i++) {
                text.append("\n  ").append(state.warnings.get(i));
            }
        }
        return text.toString();
    }

    public String compact() {
        ingest();
        WorldState state = store.loadState();
        int before = state.current.size();
        state.compact();
        store.saveState(state);
        return "Compacted " + (before - state.current.size()) + " blocks, dirty " + state.dirtyKeys().size();
    }

    public String log() {
        ingest();
        List<JsonObject> commits = store.listCommits();
        java.util.Set<String> headIds = new java.util.HashSet<>();
        if (!store.readHead().isBlank()) {
            for (JsonObject commit : store.history(store.readHead())) {
                headIds.add(Store.text(commit, "id"));
            }
        }
        commits.sort((left, right) -> Store.text(right, "created_at").compareTo(Store.text(left, "created_at")));
        if (commits.isEmpty()) {
            return "No commits yet.";
        }
        StringBuilder text = new StringBuilder();
        for (JsonObject commit : commits) {
            String id = Store.text(commit, "id");
            String branch = Store.text(commit, "branch");
            if (branch.isBlank()) {
                branch = "main";
            }
            String extra = commit.has("parent2") ? " merge" : "";
            text.append(headIds.contains(id) ? "* " : "  ")
                .append(id).append("  ")
                .append(Store.text(commit, "created_at")).append("  [")
                .append(branch).append(extra).append("]  ")
                .append(Store.text(commit, "message")).append('\n');
        }
        return text.toString().stripTrailing();
    }

    public String commit(String message) {
        if (message == null || message.isBlank()) {
            throw new OmgException("Commit message is required.");
        }
        ingest();
        WorldState state = store.loadState();
        state.compact();
        JsonArray changes = state.snapshotAgainstHead();
        if (changes.isEmpty()) {
            throw new OmgException("Nothing to commit.");
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("parent", store.readHead());
        payload.addProperty("message", message.trim());
        payload.addProperty("created_at", Store.utcNow());
        payload.addProperty("branch", store.currentBranch() == null ? "detached" : store.currentBranch());
        payload.add("changes", changes);
        JsonObject commit = store.saveCommit(payload);
        state.markCommitted();
        store.saveState(state);
        return describeCommit(commit);
    }

    public String branch(String name) {
        ingest();
        if (name == null || name.isBlank()) {
            String current = store.currentBranch();
            StringBuilder text = new StringBuilder();
            for (Map.Entry<String, String> entry : store.listBranches().entrySet()) {
                text.append(entry.getKey().equals(current) ? "* " : "  ")
                    .append(entry.getKey()).append("  ")
                    .append(entry.getValue().isBlank() ? "(no commits)" : entry.getValue())
                    .append('\n');
            }
            return text.toString().stripTrailing();
        }
        String branch = SchematicWriter.slug(name);
        if (store.listBranches().containsKey(branch)) {
            throw new OmgException("Branch already exists: " + branch);
        }
        store.writeBranch(branch, store.readHead());
        return "Created branch " + branch + " at " + (store.readHead().isBlank() ? "(no commits)" : store.readHead())
            + "\nStay on the current branch until you switch:\n  /omg switch " + branch;
    }

    public String switchBranch(String name) {
        ingest();
        return switchBranch(name, true);
    }

    private String switchBranch(String name, boolean applyWorld) {
        String branch = SchematicWriter.slug(name);
        String tip = store.readBranch(branch);
        WorldState state = store.loadState();
        Map<String, String> before = new LinkedHashMap<>(state.current);
        Map<String, String> target = tip.isBlank() ? Map.of() : restoreBlocks(tip);
        state.restore(target);
        store.attachBranch(branch);
        store.saveState(state);
        int changed = applyWorld ? WorldApply.apply(overworld(), state.current, before) : 0;
        return "Switched to branch " + branch + ", " + changed + " blocks changed";
    }

    public String merge(String name) {
        ingest();
        return merge(name, true);
    }

    private String merge(String name, boolean applyWorld) {
        String current = store.currentBranch();
        if (current == null) {
            throw new OmgException("Cannot merge while HEAD is detached. Switch to a branch first.");
        }
        String other = SchematicWriter.slug(name);
        if (other.equals(current)) {
            throw new OmgException("Cannot merge a branch into itself.");
        }
        String ours = store.readHead();
        String theirs = store.readBranch(other);
        if (theirs.isBlank()) {
            throw new OmgException("Branch " + other + " has no commits.");
        }
        WorldState state = store.loadState();
        Map<String, String> before = new LinkedHashMap<>(state.current);
        if (!ours.isBlank() && store.ancestors(ours).contains(theirs)) {
            return "Already up to date with " + other;
        }
        if (ours.isBlank() || store.ancestors(theirs).contains(ours)) {
            Map<String, String> target = restoreBlocks(theirs);
            state.restore(target);
            store.writeBranch(current, theirs);
            state.markCommitted();
            store.saveState(state);
            int changed = applyWorld ? WorldApply.apply(overworld(), state.current, before) : 0;
            return "Fast-forwarded to " + other + ", " + changed + " blocks changed";
        }
        String base = mergeBase(ours, theirs);
        MergeResult merged = threeWay(base, ours, theirs);
        if (!merged.conflicts.isEmpty()) {
            throw new OmgException("Merge conflict at " + String.join(", ", merged.conflicts.subList(0, Math.min(8, merged.conflicts.size()))));
        }
        state.restore(merged.blocks);
        JsonObject payload = new JsonObject();
        payload.addProperty("parent", ours);
        payload.addProperty("parent2", theirs);
        payload.addProperty("message", "merge " + other);
        payload.addProperty("created_at", Store.utcNow());
        payload.addProperty("branch", current);
        payload.addProperty("merge", true);
        payload.add("changes", changesBetween(restoreBlocks(ours), merged.blocks));
        JsonObject commit = store.saveCommit(payload);
        state.markCommitted();
        store.saveState(state);
        writeCommitSchematic(commit);
        int changed = applyWorld ? WorldApply.apply(overworld(), state.current, before) : 0;
        return "Merged " + other + " into " + current + ", " + changed + " blocks changed";
    }

    public String rebase(String onto) {
        ingest();
        return rebase(onto, true);
    }

    private String rebase(String onto, boolean applyWorld) {
        String current = store.currentBranch();
        if (current == null) {
            throw new OmgException("Cannot rebase while HEAD is detached. Switch to a branch first.");
        }
        String targetBranch = SchematicWriter.slug(onto);
        if (targetBranch.equals(current)) {
            throw new OmgException("Cannot rebase a branch onto itself.");
        }
        String ours = store.readHead();
        String target = store.readBranch(targetBranch);
        if (target.isBlank()) {
            throw new OmgException("Branch " + targetBranch + " has no commits.");
        }
        WorldState state = store.loadState();
        Map<String, String> before = new LinkedHashMap<>(state.current);
        if (ours.isBlank()) {
            store.writeBranch(current, target);
            Map<String, String> snapshot = restoreBlocks(target);
            state.restore(snapshot);
            store.saveState(state);
            int changed = applyWorld ? WorldApply.apply(overworld(), state.current, before) : 0;
            return "Rebased " + current + " onto " + targetBranch + ", " + changed + " blocks changed";
        }
        if (ours.equals(target) || store.ancestors(ours).contains(target) || store.ancestors(target).contains(ours)) {
            return "Already based on " + targetBranch;
        }
        String base = mergeBase(ours, target);
        List<JsonObject> replay = new ArrayList<>();
        String cursor = ours;
        while (cursor != null && !cursor.isBlank() && !cursor.equals(base)) {
            JsonObject commit = store.loadCommit(cursor);
            if (commit.has("parent2")) {
                throw new OmgException("Cannot rebase a branch that contains a merge commit.");
            }
            replay.add(commit);
            cursor = Store.text(commit, "parent");
        }
        java.util.Collections.reverse(replay);
        Map<String, String> snapshot = new LinkedHashMap<>(restoreBlocks(target));
        String parent = target;
        JsonObject last = null;
        for (JsonObject commit : replay) {
            JsonArray newChanges = new JsonArray();
            for (var element : Store.changes(commit)) {
                JsonObject change = element.getAsJsonObject();
                String key = change.get("x").getAsInt() + "," + change.get("y").getAsInt() + "," + change.get("z").getAsInt();
                String currentBlock = snapshot.getOrDefault(key, Blocks.AIR);
                String expectedOld = Blocks.normalize(change.get("old").getAsString());
                String newBlock = Blocks.normalize(change.get("new").getAsString());
                if (!Blocks.equal(currentBlock, expectedOld) && !Blocks.equal(currentBlock, newBlock)) {
                    throw new OmgException("Rebase conflict at " + key);
                }
                if (Blocks.equal(currentBlock, newBlock)) {
                    continue;
                }
                JsonObject rewritten = new JsonObject();
                rewritten.addProperty("x", change.get("x").getAsInt());
                rewritten.addProperty("y", change.get("y").getAsInt());
                rewritten.addProperty("z", change.get("z").getAsInt());
                rewritten.addProperty("old", currentBlock);
                rewritten.addProperty("new", newBlock);
                newChanges.add(rewritten);
                snapshot.put(key, newBlock);
            }
            JsonObject payload = new JsonObject();
            payload.addProperty("parent", parent);
            payload.addProperty("message", Store.text(commit, "message"));
            payload.addProperty("created_at", Store.utcNow());
            payload.addProperty("branch", current);
            payload.addProperty("rebased_from", Store.text(commit, "id"));
            payload.add("changes", newChanges);
            last = store.saveCommit(payload);
            parent = Store.text(last, "id");
            writeCommitSchematic(last);
        }
        if (last == null) {
            return "Already based on " + targetBranch;
        }
        state.restore(restoreBlocks(parent));
        state.markCommitted();
        store.saveState(state);
        int changed = applyWorld ? WorldApply.apply(overworld(), state.current, before) : 0;
        return "Rebased " + current + " onto " + targetBranch + ", " + changed + " blocks changed";
    }

    public String restore(String commitId) {
        ingest();
        return restore(commitId, true);
    }

    private String restore(String commitId, boolean applyWorld) {
        JsonObject commit = store.loadCommit(commitId);
        WorldState state = store.loadState();
        Map<String, String> before = new LinkedHashMap<>(state.current);
        Map<String, String> target = restoreBlocks(commitId);
        state.restore(target);
        moveHeadToCommit(commitId);
        store.saveState(state);
        int changed = applyWorld ? WorldApply.apply(overworld(), state.current, before) : 0;
        String branch = store.currentBranch();
        return "Restored " + Store.text(commit, "message") + " (" + commitId + "), " + changed
            + " blocks changed, branch " + (branch == null ? "(detached)" : branch);
    }

    public Map<String, String> restoreBlocks(String commitId) {
        Map<String, String> origin = new LinkedHashMap<>();
        for (JsonObject commit : store.listCommits()) {
            for (var element : Store.changes(commit)) {
                JsonObject change = element.getAsJsonObject();
                String key = change.get("x").getAsInt() + "," + change.get("y").getAsInt() + "," + change.get("z").getAsInt();
                origin.putIfAbsent(key, Blocks.normalize(change.get("old").getAsString()));
            }
        }
        Map<String, String> current = new LinkedHashMap<>(origin);
        for (JsonObject commit : store.history(commitId)) {
            for (var element : Store.changes(commit)) {
                JsonObject change = element.getAsJsonObject();
                String key = change.get("x").getAsInt() + "," + change.get("y").getAsInt() + "," + change.get("z").getAsInt();
                current.put(key, Blocks.normalize(change.get("new").getAsString()));
            }
        }
        return current;
    }

    private String describeCommit(JsonObject commit) {
        Path schematic = writeCommitSchematic(commit);
        Map<String, String> delta = deltaOf(commit);
        int[] origin = SchematicWriter.origin(delta);
        return "Commit: " + Store.text(commit, "id") + "  " + Store.text(commit, "message")
            + "\nBranch: " + Store.text(commit, "branch")
            + "\nSchematic blocks: " + delta.size()
            + "\nRestore blocks: " + restoreBlocks(Store.text(commit, "id")).size()
            + "\nOrigin: (" + origin[0] + ", " + origin[1] + ", " + origin[2] + ")"
            + (schematic == null ? "" : "\nSchematic: " + schematic)
            + "\nRestore: /omg restore " + Store.text(commit, "id");
    }

    private Path writeCommitSchematic(JsonObject commit) {
        Map<String, String> delta = deltaOf(commit);
        if (delta.isEmpty()) {
            return null;
        }
        int[] origin = SchematicWriter.origin(delta);
        String branch = Store.text(commit, "branch");
        if (branch.isBlank()) {
            branch = "main";
        }
        String stem = SchematicWriter.stem(Store.text(commit, "id"), Store.text(commit, "message"), origin, branch);
        try {
            Path local = SchematicWriter.write(store.repo.resolve("schematics"), stem, delta);
            JsonObject config = store.loadConfig();
            if (config.has("worldedit_schematics_dir")) {
                SchematicWriter.write(Path.of(config.get("worldedit_schematics_dir").getAsString()), stem, delta);
            }
            return local;
        } catch (IOException error) {
            throw new OmgException("Cannot write schematic: " + error.getMessage());
        }
    }

    private Map<String, String> deltaOf(JsonObject commit) {
        Map<String, String> delta = new LinkedHashMap<>();
        for (var element : Store.changes(commit)) {
            JsonObject change = element.getAsJsonObject();
            String key = change.get("x").getAsInt() + "," + change.get("y").getAsInt() + "," + change.get("z").getAsInt();
            delta.put(key, Blocks.normalize(change.get("new").getAsString()));
        }
        return delta;
    }

    private void moveHeadToCommit(String commitId) {
        for (Map.Entry<String, String> entry : store.listBranches().entrySet()) {
            if (commitId.equals(entry.getValue())) {
                store.attachBranch(entry.getKey());
                return;
            }
        }
        store.detachHead(commitId);
    }

    private String mergeBase(String left, String right) {
        if (left == null || left.isBlank() || right == null || right.isBlank()) {
            return "";
        }
        var leftAncestors = store.ancestors(left);
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        queue.add(right);
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            if (current == null || current.isBlank() || !seen.add(current)) {
                continue;
            }
            if (leftAncestors.contains(current)) {
                return current;
            }
            JsonObject commit = store.loadCommit(current);
            String parent = Store.text(commit, "parent");
            String parent2 = Store.text(commit, "parent2");
            if (!parent.isBlank()) {
                queue.add(parent);
            }
            if (!parent2.isBlank()) {
                queue.add(parent2);
            }
        }
        return "";
    }

    private MergeResult threeWay(String baseId, String oursId, String theirsId) {
        Map<String, String> base = baseId.isBlank() ? Map.of() : restoreBlocks(baseId);
        Map<String, String> ours = restoreBlocks(oursId);
        Map<String, String> theirs = restoreBlocks(theirsId);
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        keys.addAll(base.keySet());
        keys.addAll(ours.keySet());
        keys.addAll(theirs.keySet());
        Map<String, String> merged = new LinkedHashMap<>();
        List<String> conflicts = new ArrayList<>();
        for (String key : keys) {
            String baseBlock = base.get(key);
            String ourBlock = ours.get(key);
            String theirBlock = theirs.get(key);
            if (same(ourBlock, theirBlock)) {
                if (ourBlock != null) {
                    merged.put(key, ourBlock);
                }
                continue;
            }
            if (same(ourBlock, baseBlock)) {
                if (theirBlock != null) {
                    merged.put(key, theirBlock);
                }
                continue;
            }
            if (same(theirBlock, baseBlock)) {
                if (ourBlock != null) {
                    merged.put(key, ourBlock);
                }
                continue;
            }
            conflicts.add(key);
        }
        return new MergeResult(merged, conflicts);
    }

    private static boolean same(String left, String right) {
        if (left == null || right == null) {
            return left == null && right == null;
        }
        return Blocks.equal(left, right);
    }

    private JsonArray changesBetween(Map<String, String> oldState, Map<String, String> newState) {
        JsonArray changes = new JsonArray();
        java.util.TreeSet<String> keys = new java.util.TreeSet<>();
        keys.addAll(oldState.keySet());
        keys.addAll(newState.keySet());
        for (String key : keys) {
            String old = oldState.getOrDefault(key, Blocks.AIR);
            String next = newState.getOrDefault(key, Blocks.AIR);
            if (Blocks.equal(old, next)) {
                continue;
            }
            String[] parts = key.split(",");
            JsonObject change = new JsonObject();
            change.addProperty("x", Integer.parseInt(parts[0]));
            change.addProperty("y", Integer.parseInt(parts[1]));
            change.addProperty("z", Integer.parseInt(parts[2]));
            change.addProperty("old", old);
            change.addProperty("new", next);
            changes.add(change);
        }
        return changes;
    }

    private boolean applyLoggedFunction(WorldState state, LogEvent event) {
        if (!"function".equals(event.kind) || event.command == null) {
            return false;
        }
        Map<String, String> action = LogParser.parseOmgAction(event.command);
        if (action == null) {
            return false;
        }
        if ("internal".equals(action.get("kind"))) {
            return true;
        }
        store.saveState(state);
        try {
            if ("restore".equals(action.get("kind"))) {
                if (!Files.exists(store.commitPath(action.get("commit_id")))) {
                    return false;
                }
                restore(action.get("commit_id"), false);
            } else if ("switch".equals(action.get("kind"))) {
                switchBranch(action.get("branch"), false);
            } else if ("merge".equals(action.get("kind"))) {
                String into = action.get("into");
                if (into != null && !into.equals(store.currentBranch())) {
                    switchBranch(into, false);
                }
                merge(action.get("branch"), false);
            } else if ("rebase".equals(action.get("kind"))) {
                String branch = action.get("branch");
                if (branch != null && !branch.equals(store.currentBranch())) {
                    switchBranch(branch, false);
                }
                rebase(action.get("onto"), false);
            } else {
                return false;
            }
        } catch (OmgException error) {
            WorldState loaded = store.loadState();
            loaded.warnings.add(event.raw + " [" + error.getMessage() + "]");
            store.saveState(loaded);
        }
        List<String[]> writes = new ArrayList<>(state.recentCommandWrites);
        state.copyFrom(store.loadState());
        state.recentCommandWrites.clear();
        state.recentCommandWrites.addAll(writes);
        return true;
    }

    private boolean missedWorldChanges(WorldState state, Map<String, String> action, List<LogEvent> events, int index) {
        if (!SetOfAction(action.get("kind"))) {
            return false;
        }
        Map<String, String> result = previewAction(state, action);
        if (result == null || !mapsDiffer(state.current, result)) {
            return false;
        }
        for (int i = index + 1; i < events.size(); i++) {
            String kind = events.get(i).kind;
            if ("place".equals(kind) || "break".equals(kind)) {
                return false;
            }
            if (SetOfEdit(kind)) {
                return true;
            }
        }
        return true;
    }

    private Map<String, String> previewAction(WorldState state, Map<String, String> action) {
        try {
            Map<String, String> target = null;
            if ("restore".equals(action.get("kind"))) {
                if (!Files.exists(store.commitPath(action.get("commit_id")))) {
                    return null;
                }
                target = restoreBlocks(action.get("commit_id"));
            } else if ("switch".equals(action.get("kind"))) {
                String tip = store.readBranch(SchematicWriter.slug(action.get("branch")));
                target = tip.isBlank() ? Map.of() : restoreBlocks(tip);
            } else if ("merge".equals(action.get("kind"))) {
                String current = action.get("into") == null ? store.currentBranch() : action.get("into");
                if (current == null) {
                    return null;
                }
                target = previewMerge(action.get("branch"), current);
            } else if ("rebase".equals(action.get("kind"))) {
                String current = action.get("branch") == null ? store.currentBranch() : action.get("branch");
                if (current == null) {
                    return null;
                }
                target = previewRebase(current, action.get("onto"));
            }
            return target == null ? null : previewRestored(state, target);
        } catch (OmgException error) {
            return null;
        }
    }

    private Map<String, String> previewMerge(String other, String current) {
        String theirs = store.readBranch(SchematicWriter.slug(other));
        String ours = store.readBranch(SchematicWriter.slug(current));
        if (theirs.isBlank()) {
            return null;
        }
        if (!ours.isBlank() && store.ancestors(ours).contains(theirs)) {
            return restoreBlocks(ours);
        }
        if (ours.isBlank() || store.ancestors(theirs).contains(ours)) {
            return restoreBlocks(theirs);
        }
        MergeResult merged = threeWay(mergeBase(ours, theirs), ours, theirs);
        return merged.conflicts.isEmpty() ? merged.blocks : null;
    }

    private Map<String, String> previewRebase(String current, String onto) {
        String target = store.readBranch(SchematicWriter.slug(onto));
        String ours = store.readBranch(SchematicWriter.slug(current));
        if (target.isBlank()) {
            return null;
        }
        if (ours.isBlank()) {
            return restoreBlocks(target);
        }
        if (ours.equals(target) || store.ancestors(ours).contains(target) || store.ancestors(target).contains(ours)) {
            return restoreBlocks(ours);
        }
        String base = mergeBase(ours, target);
        List<JsonObject> replay = new ArrayList<>();
        String cursor = ours;
        while (cursor != null && !cursor.isBlank() && !cursor.equals(base)) {
            JsonObject commit = store.loadCommit(cursor);
            if (commit.has("parent2")) {
                return null;
            }
            replay.add(commit);
            cursor = Store.text(commit, "parent");
        }
        java.util.Collections.reverse(replay);
        Map<String, String> snapshot = new LinkedHashMap<>(restoreBlocks(target));
        for (JsonObject commit : replay) {
            for (var element : Store.changes(commit)) {
                JsonObject change = element.getAsJsonObject();
                String key = change.get("x").getAsInt() + "," + change.get("y").getAsInt() + "," + change.get("z").getAsInt();
                String currentBlock = snapshot.getOrDefault(key, Blocks.AIR);
                String expectedOld = Blocks.normalize(change.get("old").getAsString());
                String newBlock = Blocks.normalize(change.get("new").getAsString());
                if (!Blocks.equal(currentBlock, expectedOld) && !Blocks.equal(currentBlock, newBlock)) {
                    return null;
                }
                snapshot.put(key, newBlock);
            }
        }
        return snapshot;
    }

    private static Map<String, String> previewRestored(WorldState state, Map<String, String> target) {
        Map<String, String> restored = new LinkedHashMap<>(target);
        for (Map.Entry<String, String> entry : state.current.entrySet()) {
            if (!target.containsKey(entry.getKey())) {
                restored.put(entry.getKey(), entry.getValue());
            }
        }
        return restored;
    }

    private static boolean mapsDiffer(Map<String, String> left, Map<String, String> right) {
        java.util.Set<String> keys = new java.util.HashSet<>();
        keys.addAll(left.keySet());
        keys.addAll(right.keySet());
        for (String key : keys) {
            if (!Blocks.equal(left.getOrDefault(key, Blocks.AIR), right.getOrDefault(key, Blocks.AIR))) {
                return true;
            }
        }
        return false;
    }

    private static String selectionText(WorldState state) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, JsonObject> entry : state.weSessions.entrySet()) {
            JsonObject session = entry.getValue();
            if (!session.has("complete") || !session.get("complete").getAsBoolean()) {
                continue;
            }
            if (!session.has("pos1") || !session.get("pos1").isJsonArray() || !session.has("pos2") || !session.get("pos2").isJsonArray()) {
                continue;
            }
            var pos1 = session.getAsJsonArray("pos1");
            var pos2 = session.getAsJsonArray("pos2");
            String label = "local".equals(entry.getKey()) ? "player" : entry.getKey();
            parts.add(label + " " + pos1.get(0).getAsInt() + "," + pos1.get(1).getAsInt() + "," + pos1.get(2).getAsInt()
                + " -> " + pos2.get(0).getAsInt() + "," + pos2.get(1).getAsInt() + "," + pos2.get(2).getAsInt());
        }
        return parts.isEmpty() ? null : String.join("; ", parts);
    }

    private static String brushText(WorldState state) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, JsonObject> entry : state.weSessions.entrySet()) {
            JsonObject session = entry.getValue();
            List<String> details = new ArrayList<>();
            if (session.has("brush") && !session.get("brush").isJsonNull()) {
                details.add(session.get("brush").getAsString());
            }
            if (session.has("mask") && !session.get("mask").isJsonNull()) {
                details.add("mask " + session.get("mask").getAsString());
            }
            if (details.isEmpty()) {
                continue;
            }
            String label = "local".equals(entry.getKey()) ? "player" : entry.getKey();
            parts.add(label + " " + String.join("; ", details));
        }
        return parts.isEmpty() ? null : String.join("; ", parts);
    }

    private static boolean SetOfAction(String kind) {
        return "switch".equals(kind) || "merge".equals(kind) || "rebase".equals(kind);
    }

    private static boolean SetOfEdit(String kind) {
        return "function".equals(kind) || "fill".equals(kind) || "setblock".equals(kind)
            || "clone".equals(kind) || "place_structure".equals(kind) || "worldedit".equals(kind);
    }

    private ServerLevel overworld() {
        return server.overworld();
    }

    private void waitForLogs() {
        try {
            Thread.sleep(50L);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static JsonObject defaultConfig(MinecraftServer server, Path world) {
        Path minecraft = world.getParent() != null && world.getParent().getParent() != null
            ? world.getParent().getParent()
            : world;
        JsonObject config = new JsonObject();
        config.addProperty("minecraft_dir", minecraft.toString());
        config.addProperty("minecraft_version", "1.21.1");
        config.addProperty("assume_place_replaces_air", true);
        config.addProperty("install_to_minecraft", true);
        config.addProperty("world_name", world.getFileName().toString());
        config.addProperty("world_path", world.toString());
        config.addProperty("logs_path", world.resolve("activity_logs").toString());
        config.addProperty("datapack_dir", world.resolve("datapacks").resolve("omg").toString());
        config.addProperty("schematics_dir", world.resolve(".omg").resolve("schematics").toString());
        String folder = "omg_" + SchematicWriter.slug(world.getFileName().toString());
        config.addProperty(
            "worldedit_schematics_dir",
            minecraft.resolve("config").resolve("worldedit").resolve("schematics").resolve(folder).toString()
        );
        config.addProperty("created_at", Store.utcNow());
        return config;
    }

    private record MergeResult(Map<String, String> blocks, List<String> conflicts) {}
}
