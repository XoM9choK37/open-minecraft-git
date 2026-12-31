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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import wadrix.activitylog.util.LogReaderUtil;
import wadrix.activitylog.util.PlayerFolderUtil;

public class ActivityLogCommand {
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register((LiteralArgumentBuilder)((LiteralArgumentBuilder)Commands.literal((String)"activitylog").requires(source -> source.hasPermission(2))).then(Commands.literal((String)"inspect").then(Commands.argument((String)"player", (ArgumentType)StringArgumentType.word()).executes(context -> {
            String playerName = StringArgumentType.getString((CommandContext)context, (String)"player");
            File folder = PlayerFolderUtil.getPlayerFolderByName(((CommandSourceStack)context.getSource()).getServer(), playerName);
            if (folder == null || !folder.exists()) {
                ((CommandSourceStack)context.getSource()).sendFailure((Component)Component.literal((String)"Player logs not found."));
                return 0;
            }
            ArrayList<String> lastLines = new ArrayList<String>();
            File[] files = folder.listFiles();
            if (files == null) {
                return 0;
            }
            for (File file : files) {
                try {
                    List<String> lines = LogReaderUtil.readLastLines(file, 10);
                    int start = Math.max(lines.size() - 5, 0);
                    lastLines.addAll(lines.subList(start, lines.size()));
                }
                catch (Exception exception) {
                    // empty catch block
                }
            }
            lastLines.sort(Comparator.reverseOrder());
            ((CommandSourceStack)context.getSource()).sendSuccess(() -> Component.literal((String)("Last activities of " + playerName + ":")), false);
            int count = 0;
            for (String line : lastLines) {
                ((CommandSourceStack)context.getSource()).sendSuccess(() -> Component.literal((String)line), false);
                if (++count < 10) continue;
                break;
            }
            return 1;
        }))));
    }
}

