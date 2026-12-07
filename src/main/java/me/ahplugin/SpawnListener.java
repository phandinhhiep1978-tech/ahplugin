package me.ahplugin;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;

import java.util.EnumSet;
import java.util.Set;

/** /modspawn off cancels natural-style spawns; CUSTOM, COMMAND, eggs and plugin spawns still work. */
public class SpawnListener implements Listener {
    private static final Set<SpawnReason> BLOCKED = EnumSet.of(
            SpawnReason.NATURAL, SpawnReason.SPAWNER, SpawnReason.REINFORCEMENTS, SpawnReason.JOCKEY,
            SpawnReason.PATROL, SpawnReason.RAID, SpawnReason.VILLAGE_INVASION, SpawnReason.NETHER_PORTAL,
            SpawnReason.TRAP);

    private final Main plugin;

    public SpawnListener(Main plugin) {
        this.plugin = plugin;
    }

    @EventHandler(ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent e) {
        if (!plugin.isModSpawn() && BLOCKED.contains(e.getSpawnReason())) e.setCancelled(true);
    }
}
