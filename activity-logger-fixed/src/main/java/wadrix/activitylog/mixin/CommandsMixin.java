package wadrix.activitylog.mixin;

import com.mojang.brigadier.ParseResults;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import wadrix.activitylog.logging.CommandAudit;

@Mixin(Commands.class)
public class CommandsMixin {
    @Inject(method = "performCommand", at = @At("HEAD"))
    private void activitylog$beforeCommand(ParseResults<CommandSourceStack> parseResults, String command, CallbackInfo ci) {
        CommandAudit.before(parseResults, command);
    }

    @Inject(method = "performCommand", at = @At("RETURN"))
    private void activitylog$afterCommand(ParseResults<CommandSourceStack> parseResults, String command, CallbackInfo ci) {
        CommandAudit.after(parseResults, command);
    }
}
