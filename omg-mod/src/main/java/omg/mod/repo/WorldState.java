package omg.mod.repo;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import omg.mod.Blocks;

public class WorldState {
    public final Map<String, String> originOld = new LinkedHashMap<>();
    public final Map<String, String> current = new LinkedHashMap<>();
    public final Map<String, String> head = new LinkedHashMap<>();
    public final List<String> warnings = new ArrayList<>();
    public final List<JsonObject> unsupported = new ArrayList<>();
    public final Map<String, JsonObject> weSessions = new LinkedHashMap<>();
    public final List<String[]> recentCommandWrites = new ArrayList<>();

    public static JsonObject emptyJson() {
        JsonObject object = new JsonObject();
        object.add("origin_old", new JsonObject());
        object.add("current", new JsonObject());
        object.add("head", new JsonObject());
        object.add("warnings", new JsonArray());
        object.add("unsupported", new JsonArray());
        object.add("we_sessions", new JsonObject());
        return object;
    }

    public static WorldState fromJson(JsonObject data) {
        WorldState state = new WorldState();
        readMap(data.getAsJsonObject("origin_old"), state.originOld);
        readMap(data.getAsJsonObject("current"), state.current);
        readMap(data.getAsJsonObject("head"), state.head);
        if (data.has("warnings")) {
            data.getAsJsonArray("warnings").forEach(item -> state.warnings.add(item.getAsString()));
        }
        if (data.has("unsupported")) {
            data.getAsJsonArray("unsupported").forEach(item -> state.unsupported.add(item.getAsJsonObject()));
        }
        if (data.has("we_sessions") && data.get("we_sessions").isJsonObject()) {
            JsonObject sessions = data.getAsJsonObject("we_sessions");
            for (String key : sessions.keySet()) {
                state.weSessions.put(key, sessions.getAsJsonObject(key));
            }
        }
        return state;
    }

    public JsonObject toJson() {
        JsonObject object = emptyJson();
        object.add("origin_old", writeMap(originOld));
        object.add("current", writeMap(current));
        object.add("head", writeMap(head));
        JsonArray warningArray = new JsonArray();
        int start = Math.max(0, warnings.size() - 200);
        for (int i = start; i < warnings.size(); i++) {
            warningArray.add(warnings.get(i));
        }
        object.add("warnings", warningArray);
        JsonArray unsupportedArray = new JsonArray();
        int unsupportedStart = Math.max(0, unsupported.size() - 200);
        for (int i = unsupportedStart; i < unsupported.size(); i++) {
            unsupportedArray.add(unsupported.get(i));
        }
        object.add("unsupported", unsupportedArray);
        JsonObject sessions = new JsonObject();
        for (Map.Entry<String, JsonObject> entry : weSessions.entrySet()) {
            sessions.add(entry.getKey(), entry.getValue());
        }
        object.add("we_sessions", sessions);
        return object;
    }

    public String knownBlock(String key) {
        return current.get(key);
    }

    public void rememberOrigin(String key, String oldBlock) {
        originOld.putIfAbsent(key, Blocks.normalize(oldBlock));
    }

    public void rememberReplacedOrigin(String key, String replaced) {
        if (head.containsKey(key)) {
            return;
        }
        originOld.putIfAbsent(key, Blocks.normalize(replaced));
    }

    public boolean write(String key, String newBlock, String guessedOld, boolean rememberGuessedOrigin) {
        String normalized = Blocks.normalize(newBlock);
        String guessed = Blocks.normalize(guessedOld);
        String now = current.get(key);
        if (now == null) {
            if (rememberGuessedOrigin) {
                rememberOrigin(key, guessed);
            }
            now = guessed;
        }
        current.put(key, normalized);
        return !Blocks.equal(now, normalized);
    }

    public void applyPlace(String key, String block, String replaced) {
        if (replaced != null && !replaced.isBlank()) {
            rememberReplacedOrigin(key, replaced);
        }
        String guessed = replaced != null && !replaced.isBlank()
            ? replaced
            : current.getOrDefault(key, Blocks.AIR);
        write(key, block, guessed, true);
    }

    public void applyBreak(String key, String block, String replaced) {
        String next = replaced == null || replaced.isBlank() ? Blocks.AIR : replaced;
        if (!head.containsKey(key) && replaced != null && !replaced.isBlank()) {
            originOld.putIfAbsent(key, Blocks.normalize(block));
        }
        write(key, next, current.getOrDefault(key, block), true);
    }

    public void write(String key, String newBlock, String guessedOld) {
        write(key, newBlock, guessedOld, true);
    }

    public List<String> dirtyKeys() {
        TreeSet<String> keys = new TreeSet<>();
        keys.addAll(current.keySet());
        keys.addAll(head.keySet());
        keys.addAll(originOld.keySet());
        List<String> dirty = new ArrayList<>();
        for (String key : keys) {
            String now = current.getOrDefault(key, originOld.getOrDefault(key, Blocks.AIR));
            String committed = head.getOrDefault(key, originOld.getOrDefault(key, Blocks.AIR));
            if (!Blocks.equal(now, committed)) {
                dirty.add(key);
            }
        }
        return dirty;
    }

    public JsonArray snapshotAgainstHead() {
        JsonArray changes = new JsonArray();
        for (String key : dirtyKeys()) {
            String[] parts = key.split(",");
            String origin = originOld.getOrDefault(key, Blocks.AIR);
            String old = head.getOrDefault(key, origin);
            String next = current.getOrDefault(key, origin);
            if (Blocks.equal(old, next)) {
                continue;
            }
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

    public void compact() {
        for (String key : new ArrayList<>(current.keySet())) {
            String origin = originOld.getOrDefault(key, Blocks.AIR);
            String committed = head.getOrDefault(key, origin);
            if (Blocks.equal(current.get(key), committed) && !head.containsKey(key) && Blocks.equal(current.get(key), origin)) {
                current.remove(key);
                originOld.remove(key);
            }
        }
    }

    public void markCommitted() {
        head.clear();
        head.putAll(current);
        compact();
        unsupported.clear();
    }

    public void pruneNoise() {
        warnings.removeIf(warning ->
            warning.contains("[WorldEdit is not expanded in this version]")
                || warning.contains("[restored commit ")
                || warning.contains("clone is not expanded")
                || warning.contains("[unknown restore function]")
                || warning.contains("incomplete or unsupported")
                || warning.contains("[Branch not found:")
                || warning.contains("[Commit not found:")
                || warning.contains("Unknown schematic")
                || warning.contains("Schematic not found")
                || warning.contains("schematic not found")
        );
        unsupported.clear();
    }

    public void copyFrom(WorldState other) {
        originOld.clear();
        originOld.putAll(other.originOld);
        current.clear();
        current.putAll(other.current);
        head.clear();
        head.putAll(other.head);
        warnings.clear();
        warnings.addAll(other.warnings);
        unsupported.clear();
        unsupported.addAll(other.unsupported);
        weSessions.clear();
        weSessions.putAll(other.weSessions);
        recentCommandWrites.clear();
        recentCommandWrites.addAll(other.recentCommandWrites);
    }

    public void restore(Map<String, String> target) {
        Map<String, String> previous = new LinkedHashMap<>(current);
        current.clear();
        current.putAll(target);
        for (Map.Entry<String, String> entry : previous.entrySet()) {
            if (!target.containsKey(entry.getKey())) {
                current.put(entry.getKey(), entry.getValue());
            }
        }
        head.clear();
        head.putAll(target);
    }

    private static void readMap(JsonObject object, Map<String, String> target) {
        if (object == null) {
            return;
        }
        for (String key : object.keySet()) {
            target.put(key, Blocks.normalize(object.get(key).getAsString()));
        }
    }

    private static JsonObject writeMap(Map<String, String> source) {
        JsonObject object = new JsonObject();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            object.addProperty(entry.getKey(), entry.getValue());
        }
        return object;
    }
}
