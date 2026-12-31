package omg.mod.repo;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import omg.mod.Jsons;
import omg.mod.OmgException;

public class Store {
    public final Path root;
    public final Path repo;
    public final Path configPath;
    public final Path statePath;
    public final Path cursorsPath;
    public final Path headPath;
    public final Path commitsDir;
    public final Path refsDir;

    public Store(Path root) {
        this.root = root.toAbsolutePath().normalize();
        this.repo = this.root.resolve(".omg");
        this.configPath = this.repo.resolve("config.json");
        this.statePath = this.repo.resolve("state.json");
        this.cursorsPath = this.repo.resolve("cursors.json");
        this.headPath = this.repo.resolve("HEAD");
        this.commitsDir = this.repo.resolve("commits");
        this.refsDir = this.repo.resolve("refs").resolve("heads");
    }

    public static Store create(Path root, JsonObject config) throws IOException {
        Store store = new Store(root);
        Files.createDirectories(store.commitsDir);
        Files.createDirectories(store.repo.resolve("schematics"));
        Files.createDirectories(store.refsDir);
        Jsons.writeObject(store.configPath, config);
        Jsons.writeObject(store.statePath, WorldState.emptyJson());
        Jsons.writeObject(store.cursorsPath, new JsonObject());
        store.writeBranch("main", "");
        Files.writeString(store.headPath, "ref: refs/heads/main", StandardCharsets.UTF_8);
        Path alf = store.repo.resolve("alf.jsonl");
        if (!Files.exists(alf)) {
            Files.writeString(alf, "", StandardCharsets.UTF_8);
        }
        return store;
    }

    public static Store open(Path root) {
        Store store = new Store(root);
        if (!Files.exists(store.configPath)) {
            throw new OmgException("OMG repository not found. Run /omg init in this world.");
        }
        store.ensureBranches();
        return store;
    }

    public JsonObject loadConfig() {
        return Jsons.readObject(configPath, new JsonObject());
    }

    public WorldState loadState() {
        return WorldState.fromJson(Jsons.readObject(statePath, WorldState.emptyJson()));
    }

    public void saveState(WorldState state) {
        try {
            Jsons.writeObject(statePath, state.toJson());
        } catch (IOException error) {
            throw new OmgException("Cannot save OMG state: " + error.getMessage());
        }
    }

    public JsonObject loadCursors() {
        return Jsons.readObject(cursorsPath, new JsonObject());
    }

    public void appendAlf(java.util.List<JsonObject> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        Path alf = repo.resolve("alf.jsonl");
        try {
            Files.createDirectories(repo);
            StringBuilder text = new StringBuilder();
            for (JsonObject record : records) {
                text.append(new com.google.gson.GsonBuilder().disableHtmlEscaping().create().toJson(record)).append('\n');
            }
            Files.writeString(alf, text.toString(), StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException error) {
            throw new OmgException("Cannot append ALF: " + error.getMessage());
        }
    }

    public void saveCursors(JsonObject cursors) {
        try {
            Jsons.writeObject(cursorsPath, cursors);
        } catch (IOException error) {
            throw new OmgException("Cannot save OMG cursors: " + error.getMessage());
        }
    }

    public void ensureBranches() {
        try {
            Files.createDirectories(refsDir);
            String raw = Files.exists(headPath) ? Files.readString(headPath, StandardCharsets.UTF_8).trim() : "";
            if (raw.startsWith("ref: refs/heads/")) {
                String branch = raw.substring("ref: refs/heads/".length());
                if (!branch.isBlank() && !Files.exists(branchPath(branch))) {
                    writeBranch(branch, "");
                }
                return;
            }
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(refsDir)) {
                if (stream.iterator().hasNext()) {
                    return;
                }
            }
            writeBranch("main", raw);
            Files.writeString(headPath, "ref: refs/heads/main", StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new OmgException("Cannot read OMG branches: " + error.getMessage());
        }
    }

    public Path branchPath(String name) {
        return refsDir.resolve(name);
    }

    public void writeBranch(String name, String commitId) {
        try {
            Files.createDirectories(refsDir);
            Files.writeString(branchPath(name), commitId == null ? "" : commitId, StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new OmgException("Cannot write branch " + name);
        }
    }

    public String readBranch(String name) {
        Path path = branchPath(name);
        if (!Files.exists(path)) {
            throw new OmgException("Branch not found: " + name);
        }
        try {
            return Files.readString(path, StandardCharsets.UTF_8).trim();
        } catch (IOException error) {
            throw new OmgException("Cannot read branch " + name);
        }
    }

    public Map<String, String> listBranches() {
        Map<String, String> branches = new LinkedHashMap<>();
        if (!Files.exists(refsDir)) {
            return branches;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(refsDir)) {
            List<Path> paths = new ArrayList<>();
            stream.forEach(paths::add);
            paths.sort(Comparator.comparing(path -> path.getFileName().toString()));
            for (Path path : paths) {
                if (Files.isRegularFile(path)) {
                    branches.put(path.getFileName().toString(), Files.readString(path, StandardCharsets.UTF_8).trim());
                }
            }
        } catch (IOException error) {
            throw new OmgException("Cannot list branches");
        }
        return branches;
    }

    public String currentBranch() {
        ensureBranches();
        try {
            String raw = Files.exists(headPath) ? Files.readString(headPath, StandardCharsets.UTF_8).trim() : "";
            if (raw.startsWith("ref: refs/heads/")) {
                return raw.substring("ref: refs/heads/".length());
            }
            return null;
        } catch (IOException error) {
            return null;
        }
    }

    public String readHead() {
        ensureBranches();
        try {
            if (!Files.exists(headPath)) {
                return "";
            }
            String raw = Files.readString(headPath, StandardCharsets.UTF_8).trim();
            if (raw.startsWith("ref: refs/heads/")) {
                String branch = raw.substring("ref: refs/heads/".length());
                return branch.isBlank() ? "" : readBranch(branch);
            }
            return raw;
        } catch (IOException error) {
            return "";
        }
    }

    public void attachBranch(String name) {
        if (!listBranches().containsKey(name)) {
            throw new OmgException("Branch not found: " + name);
        }
        try {
            Files.writeString(headPath, "ref: refs/heads/" + name, StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new OmgException("Cannot attach branch " + name);
        }
    }

    public void detachHead(String commitId) {
        try {
            Files.writeString(headPath, commitId, StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new OmgException("Cannot detach HEAD");
        }
    }

    public Path commitPath(String commitId) {
        return commitsDir.resolve(commitId + ".json");
    }

    public JsonObject loadCommit(String commitId) {
        Path path = commitPath(commitId);
        if (!Files.exists(path)) {
            throw new OmgException("Commit not found: " + commitId);
        }
        JsonObject commit = Jsons.readObject(path, new JsonObject());
        if (!commit.has("id")) {
            commit.addProperty("id", commitId);
        }
        return commit;
    }

    public List<JsonObject> listCommits() {
        List<JsonObject> commits = new ArrayList<>();
        if (!Files.exists(commitsDir)) {
            return commits;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(commitsDir, "*.json")) {
            for (Path path : stream) {
                JsonObject commit = Jsons.readObject(path, new JsonObject());
                if (!commit.has("id")) {
                    String name = path.getFileName().toString();
                    commit.addProperty("id", name.substring(0, name.length() - 5));
                }
                commits.add(commit);
            }
        } catch (IOException error) {
            throw new OmgException("Cannot list commits");
        }
        commits.sort(Comparator.comparing(item -> text(item, "created_at")));
        return commits;
    }

    public List<JsonObject> history(String commitId) {
        List<JsonObject> chain = new ArrayList<>();
        String current = commitId;
        java.util.Set<String> seen = new java.util.HashSet<>();
        while (current != null && !current.isBlank()) {
            if (!seen.add(current)) {
                throw new OmgException("Commit history cycle detected.");
            }
            JsonObject commit = loadCommit(current);
            chain.add(commit);
            current = text(commit, "parent");
        }
        java.util.Collections.reverse(chain);
        return chain;
    }

    public java.util.Set<String> ancestors(String commitId) {
        java.util.Set<String> found = new java.util.HashSet<>();
        java.util.ArrayDeque<String> stack = new java.util.ArrayDeque<>();
        if (commitId != null && !commitId.isBlank()) {
            stack.push(commitId);
        }
        while (!stack.isEmpty()) {
            String current = stack.pop();
            if (current == null || current.isBlank() || !found.add(current)) {
                continue;
            }
            JsonObject commit = loadCommit(current);
            String parent = text(commit, "parent");
            String parent2 = text(commit, "parent2");
            if (!parent.isBlank()) {
                stack.push(parent);
            }
            if (!parent2.isBlank()) {
                stack.push(parent2);
            }
        }
        return found;
    }

    public JsonObject saveCommit(JsonObject payload) {
        String body = Jsons.canonical(payload);
        String commitId = Jsons.sha1_12(body);
        JsonObject stored = payload.deepCopy();
        stored.addProperty("id", commitId);
        try {
            Jsons.writeObject(commitPath(commitId), stored);
        } catch (IOException error) {
            throw new OmgException("Cannot save commit");
        }
        String branch = currentBranch();
        if (branch != null) {
            writeBranch(branch, commitId);
            attachBranch(branch);
        } else {
            detachHead(commitId);
        }
        return stored;
    }

    public static String utcNow() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }

    public static String text(JsonObject object, String key) {
        return object != null && object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : "";
    }

    public static JsonArray changes(JsonObject commit) {
        return commit.has("changes") ? commit.getAsJsonArray("changes") : new JsonArray();
    }
}
