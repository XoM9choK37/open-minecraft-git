/*
 * Decompiled with CFR 0.152.
 */
package wadrix.activitylog.logging;

public enum LogTypes {
    PICKUPS("pickups.txt"),
    BLOCK_PLACE("block_place.txt"),
    COMMANDS("commands.txt"),
    KILLS("kills.txt"),
    ADVANCEMENTS("advancements.txt"),
    JOIN("join.txt"),
    LEAVE("leave.txt"),
    CONSOLE("console.txt"),
    CRAFTING("crafting.txt"),
    EAT("eat.txt"),
    INTERACTION("interaction.txt"),
    WEATHER("weather.txt"),
    ARMOR("armor.txt"),
    DEATHS("deaths.txt"),
    BLOCK_BREAK("block_break.txt"),
    CONTAINER("container.txt"),
    EXPLOSION("explosion.txt"),
    TRADES("trades.txt"),
    CHAT("chat.txt"),
    FISHING("fishing.txt"),
    PORTALS("portals.txt"),
    DROPS("drops.txt");

    public final String file;

    private LogTypes(String file) {
        this.file = file;
    }
}

