/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  net.minecraft.server.MinecraftServer
 *  net.minecraft.server.level.ServerPlayer
 *  net.minecraft.world.level.storage.LevelResource
 */
package wadrix.activitylog.util;

import java.io.File;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

public class PlayerFolderUtil {
    public static File getPlayerFolder(ServerPlayer player) {
        if (player == null) {
            return null;
        }
        MinecraftServer server = player.getServer();
        if (server == null) {
            return null;
        }
        File worldFolder = server.getWorldPath(LevelResource.ROOT).toFile();
        File folder = new File(worldFolder, "activity_logs/players/" + String.valueOf(player.getUUID()));
        if (!folder.exists()) {
            folder.mkdirs();
        }
        return folder;
    }

    public static File getPlayerFolderByName(MinecraftServer server, String name) {
        if (server == null || name == null) {
            return null;
        }
        ServerPlayer player = server.getPlayerList().getPlayerByName(name);
        if (player == null) {
            return null;
        }
        return PlayerFolderUtil.getPlayerFolder(player);
    }

    public static File getServerFolder(MinecraftServer server) {
        if (server == null) {
            return null;
        }
        File worldFolder = server.getWorldPath(LevelResource.ROOT).toFile();
        File folder = new File(worldFolder, "activity_logs/server");
        if (!folder.exists()) {
            folder.mkdirs();
        }
        return folder;
    }
}

