package wadrix.activitylog.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import wadrix.activitylog.logging.CommandAudit;

@Mixin(LevelChunk.class)
public class LevelChunkMixin {
    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void activitylog$afterSetBlock(
        BlockPos pos,
        BlockState state,
        boolean isMoving,
        CallbackInfoReturnable<BlockState> cir
    ) {
        BlockState previous = cir.getReturnValue();
        if (previous == null) {
            return;
        }
        CommandAudit.record((LevelChunk) (Object) this, pos, previous, state);
    }
}
