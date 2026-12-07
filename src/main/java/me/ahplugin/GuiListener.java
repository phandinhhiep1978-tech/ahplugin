package me.ahplugin;

import io.papermc.paper.event.player.AsyncChatEvent;
import me.ahplugin.AuctionManager.Listing;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static me.ahplugin.AuctionManager.PAGE_SIZE;
import static me.ahplugin.AuctionManager.line;

public class GuiListener implements Listener {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    /** One player's browsing state: the list they are paging through (a snapshot, so pages stay stable). */
    static final class AhView {
        final List<Listing> list;
        int page;
        final String filter;

        AhView(List<Listing> list, int page, String filter) {
            this.list = list;
            this.page = page;
            this.filter = filter;
        }
    }

    static final class AhHolder implements InventoryHolder {
        final AhView view;
        final Listing[] slots = new Listing[PAGE_SIZE];
        Inventory inv;

        AhHolder(AhView view) { this.view = view; }

        @Override public Inventory getInventory() { return inv; }
    }

    static final class ConfirmHolder implements InventoryHolder {
        final AhView back;
        final Listing listing;
        Inventory inv;

        ConfirmHolder(AhView back, Listing listing) {
            this.back = back;
            this.listing = listing;
        }

        @Override public Inventory getInventory() { return inv; }
    }

    private final Main plugin;
    private final AuctionManager manager;
    private final Set<UUID> searching = ConcurrentHashMap.newKeySet();

    public GuiListener(Main plugin, AuctionManager manager) {
        this.plugin = plugin;
        this.manager = manager;
    }

    // ------------------------------------------------------------------ opening

    public void openMain(Player p) {
        manager.claimExpired(p);
        open(p, new AhView(manager.randomView(), 1, null));
    }

    private void open(Player p, AhView v) {
        int pages = Math.max(1, (v.list.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        v.page = Math.max(1, Math.min(v.page, pages));

        AhHolder holder = new AhHolder(v);
        Inventory inv = Bukkit.createInventory(holder, 54, Component.text("/AH (" + v.page + "/" + pages + ")"));
        holder.inv = inv;

        int start = (v.page - 1) * PAGE_SIZE;
        for (int i = 0; i < PAGE_SIZE && start + i < v.list.size(); i++) {
            Listing l = v.list.get(start + i);
            holder.slots[i] = l;
            inv.setItem(i, manager.display(l, p.getUniqueId().equals(l.seller)));
        }

        // Bottom bar: ONLY the two arrows and the sign.
        inv.setItem(45, button(Material.ARROW, "&e← Trang trước"));
        inv.setItem(49, v.filter == null
                ? button(Material.OAK_SIGN, "&6Tìm kiếm / Lọc vật phẩm", "&7Nhấp để tìm vật phẩm theo tên")
                : button(Material.OAK_SIGN, "&6Tìm kiếm / Lọc vật phẩm", "&7Đang lọc: &f" + v.filter,
                        "&7Nhấp để tìm lại", "&eChuột phải để xóa bộ lọc"));
        inv.setItem(53, button(Material.ARROW, "&eTrang tiếp theo →"));
        p.openInventory(inv);
    }

    private void openConfirm(Player p, AhView back, Listing l) {
        ConfirmHolder holder = new ConfirmHolder(back, l);
        Inventory inv = Bukkit.createInventory(holder, 27, Component.text("XÁC NHẬN MUA"));
        holder.inv = inv;
        String price = NumberUtil.format(l.price);
        inv.setItem(11, button(Material.RED_STAINED_GLASS_PANE, "&c&lTỪ CHỐI", "&7Nhấn để hủy và quay lại /ah"));
        inv.setItem(13, manager.display(l, false));
        inv.setItem(15, button(Material.LIME_STAINED_GLASS_PANE, "&a&lĐỒNG Ý", "&7Nhấn để xác nhận mua với giá &a$" + price));
        p.openInventory(inv);
    }

    private static ItemStack button(Material m, String name, String... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(line(name));
        if (lore.length > 0) {
            List<Component> l = new ArrayList<>();
            for (String s : lore) l.add(line(s));
            meta.lore(l);
        }
        it.setItemMeta(meta);
        return it;
    }

    /** Inventories are opened one tick later: opening/closing inside a click event is unreliable. */
    private void later(Runnable r) {
        Bukkit.getScheduler().runTask(plugin, r);
    }

    // ------------------------------------------------------------------ clicks

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent e) {
        Inventory top = e.getInventory();
        InventoryHolder holder = top.getHolder();
        boolean main = holder instanceof AhHolder;
        if (!main && !(holder instanceof ConfirmHolder)) return;

        e.setCancelled(true); // nothing can be taken out of, or moved into, these GUIs
        if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != top) return;
        int slot = e.getSlot();

        if (main) clickMain(p, (AhHolder) holder, slot, e.getClick().isRightClick());
        else clickConfirm(p, (ConfirmHolder) holder, slot);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent e) {
        InventoryHolder h = e.getInventory().getHolder();
        if (h instanceof AhHolder || h instanceof ConfirmHolder) e.setCancelled(true);
    }

    private void clickMain(Player p, AhHolder h, int slot, boolean right) {
        AhView v = h.view;
        if (slot == 45) { v.page--; later(() -> open(p, v)); return; }
        if (slot == 53) { v.page++; later(() -> open(p, v)); return; }
        if (slot == 49) {
            if (right && v.filter != null) {
                later(() -> open(p, new AhView(manager.randomView(), 1, null)));
            } else {
                later(() -> {
                    p.closeInventory();
                    searching.add(p.getUniqueId());
                    p.sendMessage(line("&6[AH] &eGõ tên vật phẩm cần tìm vào chat &7(ví dụ: netherite, elytra). Gõ &fcancel &7để hủy."));
                });
            }
            return;
        }
        if (slot < 0 || slot >= PAGE_SIZE || h.slots[slot] == null) return;

        Listing l = h.slots[slot];
        if (p.getUniqueId().equals(l.seller)) {
            if (right) {
                manager.reclaim(p, l);
                v.list.remove(l);
                later(() -> open(p, v));
            } else {
                p.sendMessage(line("&cĐây là vật phẩm của bạn. Chuột phải để thu hồi."));
            }
            return;
        }
        double limit = manager.getFastBuy(p.getUniqueId());
        if (limit > 0 && l.price <= limit) tryBuy(p, v, l, true);
        else later(() -> openConfirm(p, v, l));
    }

    private void clickConfirm(Player p, ConfirmHolder h, int slot) {
        if (slot == 11) later(() -> open(p, h.back));
        else if (slot == 15) tryBuy(p, h.back, h.listing, false);
    }

    private void tryBuy(Player p, AhView v, Listing l, boolean fast) {
        String price = NumberUtil.format(l.price);
        switch (manager.buy(p, l.id)) {
            case OK -> {
                v.list.remove(l);
                p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1.2f);
                p.sendMessage(line(fast
                        ? "&a[FastBuy] Đã mua nhanh vật phẩm với giá $" + price + "!"
                        : "&aĐã mua &f" + AuctionManager.niceName(l.item) + " &avới giá &a$" + price + "!"));
                later(() -> { if (fast) open(p, v); else p.closeInventory(); });
            }
            case GONE -> {
                v.list.remove(l);
                p.sendMessage(line("&cVật phẩm này đã được bán hoặc đã hết hạn!"));
                later(() -> open(p, v));
            }
            case OWN -> p.sendMessage(line("&cBạn không thể mua vật phẩm của chính mình!"));
            case NO_MONEY -> {
                p.sendMessage(line("&cBạn không đủ tiền! Cần &a$" + price));
                later(() -> open(p, v));
            }
            default -> p.sendMessage(line("&cKhông thể mua vật phẩm này. Hãy thử lại!"));
        }
    }

    // ------------------------------------------------------------------ search prompt

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        if (!searching.remove(p.getUniqueId())) return;
        e.setCancelled(true);
        String query = PLAIN.serialize(e.message()).trim();
        later(() -> {
            if (query.isEmpty() || query.equalsIgnoreCase("cancel")) {
                openMain(p);
                return;
            }
            List<Listing> found = manager.search(query);
            if (found.isEmpty()) p.sendMessage(line("&cKhông tìm thấy vật phẩm nào cho: &f" + query));
            open(p, new AhView(found, 1, query));
        });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        manager.claimExpired(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        searching.remove(e.getPlayer().getUniqueId());
    }
}
