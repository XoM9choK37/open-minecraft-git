package omg.mod.world;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.Map;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import omg.mod.OmgException;

public final class WorldApply {
    private WorldApply() {}

    public static int apply(ServerLevel level, Map<String, String> target, Map<String, String> previous) {
        int changed = 0;
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        keys.addAll(target.keySet());
        if (previous != null) {
            keys.addAll(previous.keySet());
        }
        for (String key : keys) {
            if (previous != null && !target.containsKey(key)) {
                continue;
            }
            String block = target.getOrDefault(key, omg.mod.Blocks.AIR);
            String[] parts = key.split(",");
            BlockPos pos = new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
            BlockState state = parse(level, block);
            if (!level.getBlockState(pos).equals(state)) {
                level.setBlock(pos, state, 3);
                changed++;
            }
        }
        return changed;
    }

    public static BlockState parse(ServerLevel level, String block) {
        String text = omg.mod.Blocks.normalize(block);
        try {
            return BlockStateParser.parseForBlock(
                level.registryAccess().lookupOrThrow(Registries.BLOCK),
                new StringReader(text),
                false
            ).blockState();
        } catch (CommandSyntaxException error) {
            if (omg.mod.Blocks.isAir(text)) {
                return Blocks.AIR.defaultBlockState();
            }
            throw new OmgException("Cannot place block " + text);
        }
    }
}
