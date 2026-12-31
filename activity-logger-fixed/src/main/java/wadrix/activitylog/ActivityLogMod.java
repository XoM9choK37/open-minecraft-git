package wadrix.activitylog;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import wadrix.activitylog.commands.ActivityLogClearCommand;
import wadrix.activitylog.commands.ActivityLogCommand;
import wadrix.activitylog.commands.ActivityLogInfoCommand;
import wadrix.activitylog.events.AdvancementLogger;
import wadrix.activitylog.events.ArmorLogger;
import wadrix.activitylog.events.BlockLogger;
import wadrix.activitylog.events.BrushLogger;
import wadrix.activitylog.events.ChatLogger;
import wadrix.activitylog.events.ContainerLogger;
import wadrix.activitylog.events.CraftingLogger;
import wadrix.activitylog.events.DeathLogger;
import wadrix.activitylog.events.DropLogger;
import wadrix.activitylog.events.EatLogger;
import wadrix.activitylog.events.ExplosionLogger;
import wadrix.activitylog.events.FishingLogger;
import wadrix.activitylog.events.InteractionLogger;
import wadrix.activitylog.events.KillLogger;
import wadrix.activitylog.events.PickupLogger;
import wadrix.activitylog.events.PlayerLogger;
import wadrix.activitylog.events.PortalUseLogger;
import wadrix.activitylog.events.TradeLogger;
import wadrix.activitylog.events.WandLogger;
import wadrix.activitylog.events.WeatherLogger;
import wadrix.activitylog.logging.LogService;
import wadrix.activitylog.logging.SelectionTracker;

@Mod(value = "activitylog")
public class ActivityLogMod {
    public static final String MODID = "activitylog";
    private final WeatherLogger weatherLogger = new WeatherLogger();

    public ActivityLogMod() {
        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this::onServerStarting);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
        NeoForge.EVENT_BUS.register(new PickupLogger());
        NeoForge.EVENT_BUS.register(new BlockLogger());
        NeoForge.EVENT_BUS.register(new KillLogger());
        NeoForge.EVENT_BUS.register(new AdvancementLogger());
        NeoForge.EVENT_BUS.register(new PlayerLogger());
        NeoForge.EVENT_BUS.register(new CraftingLogger());
        NeoForge.EVENT_BUS.register(new EatLogger());
        NeoForge.EVENT_BUS.register(new InteractionLogger());
        NeoForge.EVENT_BUS.register(new WandLogger());
        NeoForge.EVENT_BUS.register(new BrushLogger());
        NeoForge.EVENT_BUS.register(this.weatherLogger);
        NeoForge.EVENT_BUS.register(new ArmorLogger());
        NeoForge.EVENT_BUS.register(new DeathLogger());
        NeoForge.EVENT_BUS.register(new ContainerLogger());
        NeoForge.EVENT_BUS.register(new ExplosionLogger());
        NeoForge.EVENT_BUS.register(new TradeLogger());
        NeoForge.EVENT_BUS.register(new ChatLogger());
        NeoForge.EVENT_BUS.register(new FishingLogger());
        NeoForge.EVENT_BUS.register(new PortalUseLogger());
        NeoForge.EVENT_BUS.register(new DropLogger());
    }

    private void onServerStarting(ServerStartingEvent event) {
        this.weatherLogger.reset();
        LogService.start();
    }

    private void onServerStopping(ServerStoppingEvent event) {
        LogService.stop();
        SelectionTracker.clear();
        BrushLogger.clear();
        this.weatherLogger.reset();
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        ActivityLogCommand.register(dispatcher);
        ActivityLogInfoCommand.register(dispatcher);
        ActivityLogClearCommand.register(dispatcher);
    }
}
