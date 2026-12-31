/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  com.mojang.brigadier.CommandDispatcher
 *  com.mojang.brigadier.arguments.ArgumentType
 *  com.mojang.brigadier.builder.LiteralArgumentBuilder
 *  com.mojang.brigadier.context.CommandContext
 *  net.minecraft.commands.CommandSourceStack
 *  net.minecraft.commands.Commands
 *  net.minecraft.commands.arguments.EntityArgument
 *  net.minecraft.network.chat.Component
 *  net.minecraft.server.level.ServerPlayer
 *  net.minecraft.stats.Stats
 *  net.minecraft.world.effect.MobEffectInstance
 *  net.minecraft.world.item.ItemStack
 */
package wadrix.activitylog.commands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import java.util.stream.Collectors;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;

public class ActivityLogInfoCommand {
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register((LiteralArgumentBuilder)((LiteralArgumentBuilder)Commands.literal((String)"activitylog").requires(source -> source.hasPermission(2))).then(Commands.literal((String)"info").then(Commands.argument((String)"player", (ArgumentType)EntityArgument.player()).executes(ctx -> {
            ServerPlayer player = EntityArgument.getPlayer((CommandContext)ctx, (String)"player");
            return ActivityLogInfoCommand.showInfo((CommandSourceStack)ctx.getSource(), player);
        }))));
    }

    private static int showInfo(CommandSourceStack source, ServerPlayer player) {
        String name = player.getName().getString();
        String uuid = player.getUUID().toString();
        String ip = player.connection.getRemoteAddress().toString();
        int ping = player.connection.latency();
        String gamemode = player.gameMode.getGameModeForPlayer().getName();
        String dimension = player.level().dimension().location().toString();
        String coords = player.blockPosition().toShortString();
        float health = player.getHealth();
        int hunger = player.getFoodData().getFoodLevel();
        float saturation = player.getFoodData().getSaturationLevel();
        String mainhand = player.getMainHandItem().getHoverName().getString();
        String offhand = player.getOffhandItem().getHoverName().getString();
        String helmet = ((ItemStack)player.getInventory().armor.get(3)).getHoverName().getString();
        String chest = ((ItemStack)player.getInventory().armor.get(2)).getHoverName().getString();
        String legs = ((ItemStack)player.getInventory().armor.get(1)).getHoverName().getString();
        String boots = ((ItemStack)player.getInventory().armor.get(0)).getHoverName().getString();
        int permission = source.getServer().getProfilePermissions(player.getGameProfile());
        int playtimeTicks = player.getStats().getValue(Stats.CUSTOM.get(Stats.PLAY_TIME));
        long seconds = playtimeTicks / 20;
        long minutes = seconds / 60L;
        long hours = minutes / 60L;
        int deaths = player.getStats().getValue(Stats.CUSTOM.get(Stats.DEATHS));
        String effects = player.getActiveEffects().stream().map(MobEffectInstance::toString).collect(Collectors.joining(", "));
        if (effects.isEmpty()) {
            effects = "None";
        }
        int inventoryUsed = player.getInventory().items.stream().filter(i -> !i.isEmpty()).toArray().length;
        String finalEffects = effects;
        source.sendSuccess(() -> Component.literal((String)("\u00a76===== PLAYER INFO =====\n\u00a7eName: \u00a7f" + name + "\n\u00a7eUUID: \u00a7f" + uuid + "\n\u00a7eIP: \u00a7f" + ip + "\n\u00a7ePing: \u00a7f" + ping + " ms\n\n\u00a7eGamemode: \u00a7f" + gamemode + "\n\u00a7eDimension: \u00a7f" + dimension + "\n\u00a7eCoordinates: \u00a7f" + coords + "\n\n\u00a7eHealth: \u00a7f" + health + "\n\u00a7eHunger: \u00a7f" + hunger + "\n\u00a7eSaturation: \u00a7f" + saturation + "\n\n\u00a7eMainhand: \u00a7f" + mainhand + "\n\u00a7eOffhand: \u00a7f" + offhand + "\n\n\u00a7eHelmet: \u00a7f" + helmet + "\n\u00a7eChestplate: \u00a7f" + chest + "\n\u00a7eLeggings: \u00a7f" + legs + "\n\u00a7eBoots: \u00a7f" + boots + "\n\n\u00a7eActive Effects: \u00a7f" + finalEffects + "\n\n\u00a7ePlaytime: \u00a7f" + hours + "h " + minutes % 60L + "m\n\u00a7eDeaths: \u00a7f" + deaths + "\n\u00a7eInventory Used: \u00a7f" + inventoryUsed + "/36\n\n\u00a7ePermission Level: \u00a7f" + permission)), false);
        return 1;
    }
}

