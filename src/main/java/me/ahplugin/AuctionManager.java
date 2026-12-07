package me.ahplugin;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * All listings live in memory (main thread only). Player listings and /fastbuy limits are saved to YAML.
 * The server market (every item in prices.txt) is rebuilt on start and is not saved.
 */
public class AuctionManager {
    public static final int PAGE_SIZE = 45;
    public enum Result { OK, GONE, OWN, NO_MONEY, ERROR }

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final Pattern PRICE_LINE = Pattern.compile("^([a-z0-9_]+) - \\$([0-9,]+(?:\\.[0-9]+)?)$");

    // Creative-only or meaningless without extra data: never put these on the market.
    private static final Set<Material> SKIP = EnumSet.of(
            Material.BARRIER, Material.STRUCTURE_BLOCK, Material.STRUCTURE_VOID, Material.JIGSAW, Material.LIGHT,
            Material.COMMAND_BLOCK, Material.CHAIN_COMMAND_BLOCK, Material.REPEATING_COMMAND_BLOCK,
            Material.DEBUG_STICK, Material.KNOWLEDGE_BOOK, Material.FILLED_MAP, Material.WRITTEN_BOOK,
            Material.SPAWNER);

    public static final class Listing {
        public final UUID id;
        public final UUID seller;          // null = server market
        public final String sellerName;
        public final ItemStack item;
        public final double price;
        public volatile long expiresAt;
        final String searchKey;

        Listing(UUID id, UUID seller, String sellerName, ItemStack item, double price, long expiresAt) {
            this.id = id;
            this.seller = seller;
            this.sellerName = sellerName;
            this.item = item;
            this.price = price;
            this.expiresAt = expiresAt;
            String name = item.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ');
            ItemMeta meta = item.getItemMeta();
            if (meta != null && meta.hasDisplayName()) name += " " + PLAIN.serialize(meta.displayName()).toLowerCase(Locale.ROOT);
            this.searchKey = name;
        }

        boolean expired() {
            return seller != null && System.currentTimeMillis() > expiresAt;
        }
    }

    private final Main plugin;
    private final Economy econ;
    private final Map<UUID, Listing> listings = new ConcurrentHashMap<>();
    private final Map<Material, Double> catalog = new LinkedHashMap<>();
    private final Map<Material, Long> soldAt = new HashMap<>();
    private final Map<UUID, Double> fastBuy = new HashMap<>();
    private boolean saveScheduled;

    public AuctionManager(Main plugin, Economy econ) {
        this.plugin = plugin;
        this.econ = econ;
    }

    public static Component line(String legacy) {
        return LEGACY.deserialize(legacy).decoration(TextDecoration.ITALIC, false);
    }

    // ------------------------------------------------------------------ loading / saving

    public void load() {
        loadCatalog();
        loadData();
        fillMarket();
        plugin.getLogger().info("Auction House ready: " + catalog.size() + " market items, "
                + listings.values().stream().filter(l -> l.seller != null).count() + " player listings.");
    }

    private void loadCatalog() {
        try (InputStream in = plugin.getResource("prices.txt")) {
            if (in == null) return;
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String row;
            while ((row = reader.readLine()) != null) {
                Matcher m = PRICE_LINE.matcher(row.trim());
                if (!m.matches()) continue;
                Material mat = Material.matchMaterial(m.group(1).toUpperCase(Locale.ROOT));
                double price = Double.parseDouble(m.group(2).replace(",", ""));
                // Same item with several prices (enchant variants): keep the cheapest.
                if (mat != null && mat.isItem() && !mat.isAir() && price > 0 && !SKIP.contains(mat)) {
                    catalog.merge(mat, price, Math::min);
                }
            }
        } catch (IOException e) {
            plugin.getLogger().warning("Could not read prices.txt: " + e.getMessage());
        }
    }

    private void loadData() {
        File listingsFile = new File(plugin.getDataFolder(), "listings.yml");
        if (listingsFile.exists()) {
            ConfigurationSection root = YamlConfiguration.loadConfiguration(listingsFile).getConfigurationSection("l");
            if (root != null) {
                for (String key : root.getKeys(false)) {
                    try {
                        ConfigurationSection s = root.getConfigurationSection(key);
                        ItemStack item = ItemStack.deserializeBytes(Base64.getDecoder().decode(s.getString("item")));
                        Listing l = new Listing(UUID.fromString(key), UUID.fromString(s.getString("seller")),
                                s.getString("name", "?"), item, s.getDouble("price"), s.getLong("expires"));
                        listings.put(l.id, l);
                    } catch (Exception e) {
                        plugin.getLogger().warning("Skipped broken listing " + key + ": " + e.getMessage());
                    }
                }
            }
        }
        File playersFile = new File(plugin.getDataFolder(), "players.yml");
        if (playersFile.exists()) {
            ConfigurationSection s = YamlConfiguration.loadConfiguration(playersFile).getConfigurationSection("fastbuy");
            if (s != null) {
                for (String key : s.getKeys(false)) {
                    try { fastBuy.put(UUID.fromString(key), s.getDouble(key)); } catch (IllegalArgumentException ignored) { }
                }
            }
        }
    }

    private void markDirty() {
        if (saveScheduled) return;
        saveScheduled = true;
        Bukkit.getScheduler().runTaskLater(plugin, () -> { saveScheduled = false; save(false); }, 100L);
    }

    /** Snapshot is built on the main thread; only the disk write goes async. */
    public void save(boolean sync) {
        YamlConfiguration l = new YamlConfiguration();
        for (Listing x : listings.values()) {
            if (x.seller == null) continue;
            String k = "l." + x.id;
            l.set(k + ".seller", x.seller.toString());
            l.set(k + ".name", x.sellerName);
            l.set(k + ".price", x.price);
            l.set(k + ".expires", x.expiresAt);
            l.set(k + ".item", Base64.getEncoder().encodeToString(x.item.serializeAsBytes()));
        }
        YamlConfiguration p = new YamlConfiguration();
        fastBuy.forEach((id, v) -> { if (v > 0) p.set("fastbuy." + id, v); });
        String listingsYaml = l.saveToString();
        String playersYaml = p.saveToString();

        Runnable write = () -> {
            try {
                File dir = plugin.getDataFolder();
                dir.mkdirs();
                Files.writeString(new File(dir, "listings.yml").toPath(), listingsYaml, StandardCharsets.UTF_8);
                Files.writeString(new File(dir, "players.yml").toPath(), playersYaml, StandardCharsets.UTF_8);
            } catch (IOException e) {
                plugin.getLogger().severe("Could not save auction data: " + e.getMessage());
            }
        };
        if (sync || !plugin.isEnabled()) write.run();
        else Bukkit.getScheduler().runTaskAsynchronously(plugin, write);
    }

    // ------------------------------------------------------------------ market upkeep

    private long randomExpiry(long now) {
        long min = plugin.getConfig().getLong("market.min-hours", 6) * 3_600_000L;
        long max = Math.max(min, plugin.getConfig().getLong("market.max-hours", 48) * 3_600_000L);
        return now + ThreadLocalRandom.current().nextLong(min, max + 1);
    }

    private void fillMarket() {
        long now = System.currentTimeMillis();
        long restock = plugin.getConfig().getLong("market.restock-minutes", 5) * 60_000L;
        String name = plugin.getConfig().getString("market.seller-name", "Chợ Server");
        Set<Material> have = new HashSet<>();
        for (Listing l : listings.values()) if (l.seller == null) have.add(l.item.getType());

        for (Map.Entry<Material, Double> e : catalog.entrySet()) {
            Material m = e.getKey();
            if (have.contains(m)) continue;
            Long sold = soldAt.get(m);
            if (sold != null && now - sold < restock) continue;
            soldAt.remove(m);
            Listing l = new Listing(UUID.randomUUID(), null, name, new ItemStack(m), e.getValue(), randomExpiry(now));
            listings.put(l.id, l);
        }
    }

    /** Runs every minute: renews market timers, returns expired player items, restocks bought market items. */
    public void sweep() {
        long now = System.currentTimeMillis();
        for (Listing l : listings.values()) {
            if (now <= l.expiresAt) continue;
            if (l.seller == null) {
                l.expiresAt = randomExpiry(now);
            } else {
                Player p = Bukkit.getPlayer(l.seller);
                if (p != null) claimExpired(p);
            }
        }
        fillMarket();
    }

    /** Gives back this player's expired listings (called on join, on /ah and by the sweep). */
    public void claimExpired(Player p) {
        boolean changed = false;
        for (Listing l : listings.values()) {
            if (p.getUniqueId().equals(l.seller) && l.expired() && listings.remove(l.id, l)) {
                give(p, l.item);
                p.sendMessage(line("&e[AH] Vật phẩm hết hạn đã được trả lại: &f" + niceName(l.item)));
                changed = true;
            }
        }
        if (changed) markDirty();
    }

    // ------------------------------------------------------------------ views

    private List<Listing> active() {
        long now = System.currentTimeMillis();
        return listings.values().stream()
                .filter(l -> l.seller == null || now <= l.expiresAt)
                .collect(Collectors.toCollection(ArrayList::new));
    }

    /** Fresh random order every time /ah is opened. */
    public List<Listing> randomView() {
        List<Listing> all = active();
        Collections.shuffle(all);
        return all;
    }

    /** Every word must appear in the item name; cheapest first. */
    public List<Listing> search(String query) {
        String[] words = query.toLowerCase(Locale.ROOT).replace('_', ' ').trim().split("\\s+");
        List<Listing> out = active().stream().filter(l -> {
            for (String w : words) if (!l.searchKey.contains(w)) return false;
            return true;
        }).collect(Collectors.toCollection(ArrayList::new));
        out.sort(Comparator.comparingDouble(l -> l.price));
        return out;
    }

    public ItemStack display(Listing l, boolean own) {
        ItemStack it = l.item.clone();
        ItemMeta meta = it.getItemMeta();
        List<Component> lore = meta.hasLore() ? new ArrayList<>(meta.lore()) : new ArrayList<>();
        lore.add(line("&8&m------------------------"));
        lore.add(line("&7Người bán: &f" + l.sellerName));
        lore.add(line("&7Giá: &a$" + NumberUtil.format(l.price)));
        lore.add(line("&7Thời gian còn lại: &e" + NumberUtil.timeLeft(l.expiresAt - System.currentTimeMillis())));
        lore.add(line(own ? "&eChuột phải để thu hồi vật phẩm của bạn" : "&eNhấp để mua vật phẩm này!"));
        meta.lore(lore);
        it.setItemMeta(meta);
        return it;
    }

    public Listing get(UUID id) {
        return listings.get(id);
    }

    // ------------------------------------------------------------------ selling / buying

    /** Lists the item in the main hand. Returns an error message, or null on success. */
    public String sell(Player p, double price) {
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand.getType().isAir()) return "&cHãy cầm vật phẩm muốn bán trên tay chính!";
        double max = plugin.getConfig().getDouble("max-price", 1e15);
        if (price <= 0 || price > max) return "&cGiá phải từ $1 đến $" + NumberUtil.format(max) + ".";
        int limit = plugin.getConfig().getInt("max-listings-per-player", 20);
        long own = listings.values().stream().filter(l -> p.getUniqueId().equals(l.seller)).count();
        if (own >= limit) return "&cBạn chỉ được đăng tối đa " + limit + " vật phẩm cùng lúc.";

        long expires = System.currentTimeMillis() + plugin.getConfig().getLong("listing-hours", 48) * 3_600_000L;
        Listing l = new Listing(UUID.randomUUID(), p.getUniqueId(), p.getName(), hand.clone(), price, expires);
        p.getInventory().setItemInMainHand(null);
        listings.put(l.id, l);
        markDirty();
        p.sendMessage(line("&aĐã đăng bán &f" + niceName(l.item) + " &avới giá &a$" + NumberUtil.format(price)));
        return null;
    }

    public boolean reclaim(Player p, Listing l) {
        if (!p.getUniqueId().equals(l.seller) || !listings.remove(l.id, l)) return false;
        give(p, l.item);
        markDirty();
        p.sendMessage(line("&aĐã thu hồi &f" + niceName(l.item)));
        return true;
    }

    /**
     * Everything runs on the main thread, and the listing is removed from the map BEFORE money moves,
     * so two clicks on the same item can never both succeed (no duplication).
     */
    public Result buy(Player buyer, UUID id) {
        Listing l = listings.get(id);
        if (l == null || l.expired()) return Result.GONE;
        if (buyer.getUniqueId().equals(l.seller)) return Result.OWN;
        if (!econ.has(buyer, l.price)) return Result.NO_MONEY;
        if (!listings.remove(id, l)) return Result.GONE;

        EconomyResponse paid = econ.withdrawPlayer(buyer, l.price);
        if (!paid.transactionSuccess()) {
            listings.put(id, l);
            return Result.NO_MONEY;
        }
        if (l.seller != null) {
            econ.depositPlayer(Bukkit.getOfflinePlayer(l.seller), l.price);
            Player seller = Bukkit.getPlayer(l.seller);
            if (seller != null) {
                seller.sendMessage(line("&a[AH] &f" + buyer.getName() + " &ađã mua &f" + niceName(l.item)
                        + " &avới giá &a$" + NumberUtil.format(l.price)));
            }
            markDirty();
        } else {
            soldAt.put(l.item.getType(), System.currentTimeMillis());
        }
        give(buyer, l.item);
        return Result.OK;
    }

    private void give(Player p, ItemStack item) {
        p.getInventory().addItem(item.clone()).values()
                .forEach(left -> p.getWorld().dropItemNaturally(p.getLocation(), left));
    }

    public static String niceName(ItemStack item) {
        ItemMeta meta = item.getItemMeta();
        String name;
        if (meta != null && meta.hasDisplayName()) {
            name = PLAIN.serialize(meta.displayName());
        } else {
            StringBuilder sb = new StringBuilder();
            for (String w : item.getType().name().toLowerCase(Locale.ROOT).split("_")) {
                sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1)).append(' ');
            }
            name = sb.toString().trim();
        }
        return item.getAmount() > 1 ? name + " x" + item.getAmount() : name;
    }

    // ------------------------------------------------------------------ /fastbuy

    public double getFastBuy(UUID id) {
        return fastBuy.getOrDefault(id, 0d);
    }

    public void setFastBuy(UUID id, double limit) {
        if (limit > 0) fastBuy.put(id, limit);
        else fastBuy.remove(id);
        markDirty();
    }
}
