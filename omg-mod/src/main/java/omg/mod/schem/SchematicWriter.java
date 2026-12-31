package omg.mod.schem;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import omg.mod.Blocks;

public final class SchematicWriter {
    private SchematicWriter() {}

    public static Path write(Path folder, String name, Map<String, String> blocks) throws IOException {
        if (blocks == null || blocks.isEmpty()) {
            return null;
        }
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (String key : blocks.keySet()) {
            int[] pos = parse(key);
            minX = Math.min(minX, pos[0]);
            minY = Math.min(minY, pos[1]);
            minZ = Math.min(minZ, pos[2]);
            maxX = Math.max(maxX, pos[0]);
            maxY = Math.max(maxY, pos[1]);
            maxZ = Math.max(maxZ, pos[2]);
        }
        int width = maxX - minX + 1;
        int height = maxY - minY + 1;
        int length = maxZ - minZ + 1;
        Map<String, Integer> palette = new LinkedHashMap<>();
        palette.put(Blocks.AIR, 0);
        int[] data = new int[width * height * length];
        for (Map.Entry<String, String> entry : blocks.entrySet()) {
            int[] pos = parse(entry.getKey());
            String block = Blocks.normalize(entry.getValue());
            int index = palette.computeIfAbsent(block, ignored -> palette.size());
            int x = pos[0] - minX;
            int y = pos[1] - minY;
            int z = pos[2] - minZ;
            data[(y * length + z) * width + x] = index;
        }
        CompoundTag root = new CompoundTag();
        root.putInt("Version", 2);
        root.putInt("DataVersion", 3955);
        root.putShort("Width", (short) width);
        root.putShort("Height", (short) height);
        root.putShort("Length", (short) length);
        root.putIntArray("Offset", new int[] {minX, minY, minZ});
        CompoundTag paletteTag = new CompoundTag();
        for (Map.Entry<String, Integer> entry : palette.entrySet()) {
            paletteTag.putInt(entry.getKey(), entry.getValue());
        }
        root.put("Palette", paletteTag);
        root.putInt("PaletteMax", palette.size());
        root.putByteArray("BlockData", encodeVarints(data));
        Files.createDirectories(folder);
        Path path = folder.resolve(name + ".schem");
        NbtIo.writeCompressed(root, path);
        return path;
    }

    public static int[] origin(Map<String, String> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return new int[] {0, 0, 0};
        }
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        for (String key : blocks.keySet()) {
            int[] pos = parse(key);
            minX = Math.min(minX, pos[0]);
            minY = Math.min(minY, pos[1]);
            minZ = Math.min(minZ, pos[2]);
        }
        return new int[] {minX, minY, minZ};
    }

    public static String slug(String text) {
        String slug = text == null ? "" : text.trim().toLowerCase().replaceAll("[^a-zA-Z0-9]+", "_").replaceAll("^_|_$", "");
        return slug.isBlank() ? "commit" : slug;
    }

    public static String stem(String commitId, String message, int[] origin, String branch) {
        return slug(branch) + "_" + slug(message) + "_at_" + origin[0] + "_" + origin[1] + "_" + origin[2] + "_" + commitId;
    }

    private static int[] parse(String key) {
        String[] parts = key.split(",");
        return new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])};
    }

    private static byte[] encodeVarints(int[] values) {
        List<Byte> bytes = new ArrayList<>();
        for (int value : values) {
            int current = value;
            while ((current & ~0x7F) != 0) {
                bytes.add((byte) ((current & 0x7F) | 0x80));
                current >>>= 7;
            }
            bytes.add((byte) current);
        }
        byte[] out = new byte[bytes.size()];
        for (int i = 0; i < bytes.size(); i++) {
            out[i] = bytes.get(i);
        }
        return out;
    }
}
