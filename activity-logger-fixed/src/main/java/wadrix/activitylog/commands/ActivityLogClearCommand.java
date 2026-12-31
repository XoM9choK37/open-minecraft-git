/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  com.mojang.brigadier.CommandDispatcher
 *  com.mojang.brigadier.arguments.ArgumentType
 *  com.mojang.brigadier.arguments.StringArgumentType
 *  com.mojang.brigadier.builder.LiteralArgumentBuilder
 *  com.mojang.brigadier.context.CommandContext
 *  net.minecraft.commands.CommandSourceStack
 *  net.minecraft.commands.Commands
 *  net.minecraft.network.chat.Component
 */
package wadrix.activitylog.commands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import java.io.File;
import java.nio.file.Files;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import wadrix.activitylog.util.PlayerFolderUtil;

public class ActivityLogClearCommand {
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register((LiteralArgumentBuilder)((LiteralArgumentBuilder)Commands.literal((String)"activitylog").requires(src -> src.hasPermission(2))).then(((LiteralArgumentBuilder)Commands.literal((String)"clear").then(Commands.literal((String)"server").executes(ctx -> {
            File folder = PlayerFolderUtil.getServerFolder(((CommandSourceStack)ctx.getSource()).getServer());
            if (folder != null) {
                ActivityLogClearCommand.clearFolder(folder);
            }
            ((CommandSourceStack)ctx.getSource()).sendSuccess(() -> Component.literal((String)"Server logs cleared."), true);
            return 1;
        }))).then(Commands.literal((String)"player").then(Commands.argument((String)"player", (ArgumentType)StringArgumentType.word()).executes(ctx -> {
            String playerName = StringArgumentType.getString((CommandContext)ctx, (String)"player");
            File folder = PlayerFolderUtil.getPlayerFolderByName(((CommandSourceStack)ctx.getSource()).getServer(), playerName);
            if (folder != null) {
                ActivityLogClearCommand.clearFolder(folder);
                ((CommandSourceStack)ctx.getSource()).sendSuccess(() -> Component.literal((String)("Logs for player " + playerName + " cleared.")), true);
            } else {
                ((CommandSourceStack)ctx.getSource()).sendFailure((Component)Component.literal((String)"Player logs not found."));
            }
            return 1;
        })))));
    }

    private static void clearFolder(File folder) {
        File[] files;
        if (folder.exists() && folder.isDirectory() && (files = folder.listFiles()) != null) {
            for (File f : files) {
                try {
                    Files.deleteIfExists(f.toPath());
                }
                catch (Exception exception) {
                    // empty catch block
                }
            }
        }
    }
}

