package omg.mod;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import omg.mod.command.OmgCommands;

@Mod(OmgMod.MOD_ID)
public class OmgMod {
    public static final String MOD_ID = "omg";

    public OmgMod(IEventBus modBus) {
        NeoForge.EVENT_BUS.addListener(this::registerCommands);
    }

    private void registerCommands(RegisterCommandsEvent event) {
        OmgCommands.register(event.getDispatcher());
    }
}
