package omg.mod.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import omg.mod.OmgException;
import omg.mod.repo.Repository;

public final class OmgCommands {
    private OmgCommands() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
            Commands.literal("omg")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("help").executes(ctx -> help(ctx.getSource())))
                .then(Commands.literal("init").executes(ctx -> run(ctx.getSource(), repo -> {
                    return "Initialized OMG in " + repo.store.root;
                }, true)))
                .then(Commands.literal("status").executes(ctx -> run(ctx.getSource(), Repository::status, false)))
                .then(Commands.literal("log").executes(ctx -> run(ctx.getSource(), Repository::log, false)))
                .then(Commands.literal("commit")
                    .then(Commands.argument("message", StringArgumentType.greedyString())
                        .executes(ctx -> run(ctx.getSource(), repo -> repo.commit(StringArgumentType.getString(ctx, "message")), false))))
                .then(Commands.literal("branch")
                    .executes(ctx -> run(ctx.getSource(), repo -> repo.branch(null), false))
                    .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> run(ctx.getSource(), repo -> repo.branch(StringArgumentType.getString(ctx, "name")), false))))
                .then(Commands.literal("switch")
                    .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> run(ctx.getSource(), repo -> repo.switchBranch(StringArgumentType.getString(ctx, "name")), false))))
                .then(Commands.literal("merge")
                    .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> run(ctx.getSource(), repo -> repo.merge(StringArgumentType.getString(ctx, "name")), false))))
                .then(Commands.literal("rebase")
                    .then(Commands.argument("onto", StringArgumentType.word())
                        .executes(ctx -> run(ctx.getSource(), repo -> repo.rebase(StringArgumentType.getString(ctx, "onto")), false))))
                .then(Commands.literal("restore")
                    .then(Commands.argument("commit", StringArgumentType.word())
                        .executes(ctx -> run(ctx.getSource(), repo -> repo.restore(StringArgumentType.getString(ctx, "commit")), false))))
                .then(Commands.literal("compact").executes(ctx -> run(ctx.getSource(), Repository::compact, false)))
                .executes(ctx -> help(ctx.getSource()))
        );
    }

    private static int help(CommandSourceStack source) {
        source.sendSuccess(() -> Component.literal(
            "/omg init | status | log | commit <message> | branch [name] | switch <branch> | merge <branch> | rebase <onto> | restore <commit> | compact"
        ), false);
        return 1;
    }

    private static int run(CommandSourceStack source, RepoAction action, boolean create) {
        try {
            Repository repo = Repository.openOrInit(source.getServer(), create);
            String text = action.run(repo);
            for (String line : text.split("\n")) {
                source.sendSuccess(() -> Component.literal("[OMG] " + line), false);
            }
            return 1;
        } catch (OmgException error) {
            source.sendFailure(Component.literal("[OMG] " + error.getMessage()));
            return 0;
        } catch (Exception error) {
            source.sendFailure(Component.literal("[OMG] " + error.getMessage()));
            return 0;
        }
    }

    @FunctionalInterface
    private interface RepoAction {
        String run(Repository repo);
    }
}
