package me.ahplugin;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;

import static me.ahplugin.AuctionManager.line;

/** /ah, /ah sell <price>, /fastbuy <amount|off>, /modspawn <on|off> */
public class CommandHandler implements TabExecutor {
    private final Main plugin;
    private final AuctionManager manager;
    private final GuiListener gui;

    public CommandHandler(Main plugin, AuctionManager manager, GuiListener gui) {
        this.plugin = plugin;
        this.manager = manager;
        this.gui = gui;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        switch (cmd.getName().toLowerCase(Locale.ROOT)) {
            case "modspawn" -> modSpawn(sender, args);
            case "ah" -> {
                if (sender instanceof Player p) ah(p, args);
                else sender.sendMessage("Players only.");
            }
            case "fastbuy" -> {
                if (sender instanceof Player p) fastBuy(p, args);
                else sender.sendMessage("Players only.");
            }
            default -> { }
        }
        return true;
    }

    private void ah(Player p, String[] args) {
        if (args.length == 0) {
            gui.openMain(p);
        } else if (args[0].equalsIgnoreCase("sell")) {
            double price = args.length > 1 ? NumberUtil.parse(args[1]) : -1;
            if (price <= 0) {
                p.sendMessage(line("&cDùng: /ah sell <giá> &7(ví dụ: 1k, 5m, 1.5b)"));
                return;
            }
            String error = manager.sell(p, price);
            if (error != null) p.sendMessage(line(error));
        } else {
            p.sendMessage(line("&cDùng: /ah hoặc /ah sell <giá>"));
        }
    }

    private void fastBuy(Player p, String[] args) {
        if (args.length != 1) {
            double now = manager.getFastBuy(p.getUniqueId());
            p.sendMessage(line("&eFastBuy hiện tại: " + (now > 0 ? "&a$" + NumberUtil.format(now) : "&cTẮT")
                    + " &7(Dùng: /fastbuy <số tiền|off>)"));
            return;
        }
        double limit = args[0].equalsIgnoreCase("off") ? 0 : NumberUtil.parse(args[0]);
        if (limit < 0) {
            p.sendMessage(line("&cSố tiền không hợp lệ. Ví dụ: /fastbuy 500k, /fastbuy 5m, /fastbuy off"));
            return;
        }
        manager.setFastBuy(p.getUniqueId(), limit);
        p.sendMessage(line(limit > 0
                ? "&a[FastBuy] Mua nhanh các vật phẩm có giá từ &f$" + NumberUtil.format(limit) + " &atrở xuống."
                : "&e[FastBuy] Đã &cTẮT&e. Mọi giao dịch sẽ cần xác nhận."));
    }

    private void modSpawn(CommandSender sender, String[] args) {
        if (args.length != 1 || !(args[0].equalsIgnoreCase("on") || args[0].equalsIgnoreCase("off"))) {
            sender.sendMessage(line("&cDùng: /modspawn <on|off>"));
            return;
        }
        boolean on = args[0].equalsIgnoreCase("on");
        plugin.setModSpawn(on);
        sender.sendMessage(line("&eTrạng thái ModSpawn: " + (on ? "&aBẬT" : "&cTẮT")));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length != 1) return List.of();
        List<String> options = switch (cmd.getName().toLowerCase(Locale.ROOT)) {
            case "ah" -> List.of("sell");
            case "fastbuy" -> List.of("off", "100k", "1m", "5m");
            case "modspawn" -> List.of("on", "off");
            default -> List.of();
        };
        String typed = args[0].toLowerCase(Locale.ROOT);
        return options.stream().filter(s -> s.startsWith(typed)).toList();
    }
}
