package me.ahplugin;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

public class Main extends JavaPlugin {
    private AuctionManager auctions;
    private boolean modSpawn;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        modSpawn = getConfig().getBoolean("modspawn", true);
        // The economy plugin (EssentialsX, CMI...) may register after us, so hook up on the next tick.
        getServer().getScheduler().runTask(this, this::init);
    }

    private void init() {
        RegisteredServiceProvider<Economy> rsp = getServer().getServicesManager().getRegistration(Economy.class);
        if (rsp == null) {
            getLogger().severe("Vault is installed but no economy plugin was found. Disabling AHPlugin.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        auctions = new AuctionManager(this, rsp.getProvider());
        auctions.load();

        GuiListener gui = new GuiListener(this, auctions);
        getServer().getPluginManager().registerEvents(gui, this);
        getServer().getPluginManager().registerEvents(new SpawnListener(this), this);

        CommandHandler handler = new CommandHandler(this, auctions, gui);
        for (String name : new String[]{"ah", "fastbuy", "modspawn"}) {
            PluginCommand c = getCommand(name);
            if (c != null) {
                c.setExecutor(handler);
                c.setTabCompleter(handler);
            }
        }
        getServer().getScheduler().runTaskTimer(this, auctions::sweep, 1200L, 1200L);
    }

    @Override
    public void onDisable() {
        if (auctions != null) auctions.save(true);
    }

    public boolean isModSpawn() {
        return modSpawn;
    }

    public void setModSpawn(boolean on) {
        modSpawn = on;
        getConfig().set("modspawn", on);
        saveConfig();
    }
}
