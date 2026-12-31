package omg.mod;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

public final class Blocks {
    public static final String AIR = "minecraft:air";
    private static final Map<String, Map<String, String>> DEFAULTS = loadDefaults();

    private Blocks() {}

    public static String normalize(String block) {
        if (block == null || block.isBlank()) {
            return AIR;
        }
        String text = block.trim();
        String name = text;
        Map<String, String> props = new LinkedHashMap<>();
        int bracket = text.indexOf('[');
        if (bracket >= 0 && text.endsWith("]")) {
            name = text.substring(0, bracket);
            String raw = text.substring(bracket + 1, text.length() - 1);
            if (!raw.isBlank()) {
                for (String part : raw.split(",")) {
                    int eq = part.indexOf('=');
                    if (eq > 0) {
                        props.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
                    }
                }
            }
        }
        if (!name.contains(":")) {
            name = "minecraft:" + name;
        }
        Map<String, String> merged = new TreeMap<>();
        Map<String, String> defaults = DEFAULTS.getOrDefault(name.substring(name.indexOf(':') + 1), Map.of());
        merged.putAll(defaults);
        merged.putAll(props);
        if (merged.isEmpty()) {
            return name;
        }
        StringBuilder builder = new StringBuilder(name).append('[');
        boolean first = true;
        for (Map.Entry<String, String> entry : merged.entrySet()) {
            if (!first) {
                builder.append(',');
            }
            first = false;
            builder.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return builder.append(']').toString();
    }

    public static boolean equal(String left, String right) {
        if (left == null || right == null) {
            return left == right;
        }
        return normalize(left).equals(normalize(right));
    }

    public static boolean isAir(String block) {
        return block != null && AIR.equals(normalize(block));
    }

    private static Map<String, Map<String, String>> loadDefaults() {
        try (InputStreamReader reader = new InputStreamReader(
            Blocks.class.getResourceAsStream("/block_defaults.json"),
            StandardCharsets.UTF_8
        )) {
            return new Gson().fromJson(reader, new TypeToken<Map<String, Map<String, String>>>() {}.getType());
        } catch (Exception error) {
            return Map.of();
        }
    }
}
