package dev.ourgame.auction;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** A player auction paid in items (diamonds by default). /ah opens it as a chest menu. */
public final class AuctionPlugin extends JavaPlugin implements Listener, TabExecutor {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final List<String> CURRENCIES = List.of("diamond", "emerald", "iron_ingot", "gold_ingot", "netherite_ingot",
            "copper_ingot", "coal", "lapis_lazuli", "redstone", "quartz", "experience_bottle");

    private Store store;
    private File tradeLog;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!getDataFolder().isDirectory() && !getDataFolder().mkdirs()) getLogger().warning("Could not create " + getDataFolder());
        store = new Store(new File(getDataFolder(), "data.yml"), getLogger());
        store.load();
        tradeLog = new File(getDataFolder(), "trades.log");
        getServer().getPluginManager().registerEvents(this, this);
        PluginCommand cmd = getCommand("ah");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }
        getServer().getScheduler().runTaskTimer(this, this::expire, 20L * 30, 20L * 60);
        getLogger().info(store.listings().size() + " lots on sale");
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getOpenInventory().getTopInventory().getHolder(false) instanceof Menus.Menu) p.closeInventory();
        }
    }

    Store store() {
        return store;
    }

    int durationHours() {
        return Math.max(1, getConfig().getInt("duration-hours", 48));
    }

    int maxListings(Player p) {
        return p.hasPermission("auction.unlimited") ? 999 : Math.max(1, getConfig().getInt("max-listings", 10));
    }

    // ------------------------------------------------------------------ messages

    void msg(Player p, String text) {
        p.sendMessage(prefix().append(Component.text(text, NamedTextColor.WHITE)));
    }

    void msg(Player p, Component text) {
        p.sendMessage(prefix().append(text.colorIfAbsent(NamedTextColor.WHITE)));
    }

    private static Component prefix() {
        return Component.text("[Аукцион] ", Menus.GOLD);
    }

    void click(Player p) {
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.2f);
    }

    private static Component items(ItemStack it) {
        return it.effectiveName().hoverEvent(it.asHoverEvent()).append(Component.text(it.getAmount() > 1 ? " ×" + it.getAmount() : ""));
    }

    private static Component price(Material m, int n) {
        return Component.text(n + " × ", Menus.GOLD).append(Component.translatable(m.translationKey(), Menus.GOLD));
    }

    private void logTrade(String line) {
        try (FileWriter w = new FileWriter(tradeLog, true)) {
            w.write(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME) + " " + line + "\n");
        } catch (IOException e) {
            getLogger().warning("Could not write trades.log: " + e.getMessage());
        }
    }

    private static String describe(ItemStack it) {
        return it.getType().getKey().getKey() + " x" + it.getAmount();
    }

    // ------------------------------------------------------------------ menus

    /** Opens a menu on the next tick (opening an inventory inside a click event is not safe). */
    void reopen(Player p, Menus.Menu menu) {
        Bukkit.getScheduler().runTask(this, () -> {
            if (p.isOnline()) menu.open();
        });
    }

    /** Redraws every open auction menu, after anything changed. */
    private void refreshViewers() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getOpenInventory().getTopInventory().getHolder(false) instanceof Menus.Menu m) m.render();
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder(false) instanceof Menus.Menu menu)) return;
        event.setCancelled(true);                       // nothing moves in or out of an auction menu by hand
        if (!(event.getWhoClicked() instanceof Player p) || !p.equals(menu.viewer)) return;
        if (event.getClickedInventory() != event.getView().getTopInventory()) return;
        menu.click(event.getRawSlot(), event.getClick());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof Menus.Menu) event.setCancelled(true);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        int n = store.boxSize(p.getUniqueId());
        if (n <= 0) return;
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!p.isOnline()) return;
            p.sendMessage(prefix().append(Component.text("В твоём ящике " + n + " предм. (выручка или вещи). Забрать: ", NamedTextColor.WHITE))
                    .append(Component.text("/ah box", NamedTextColor.YELLOW).clickEvent(ClickEvent.runCommand("/ah box"))));
        }, 100L);
    }

    // ------------------------------------------------------------------ payment in items

    /** Only plain items count as money: no custom names, enchantments or other changes. */
    private static boolean isCurrency(ItemStack it, Material m) {
        return it != null && it.getType() == m && it.isSimilar(new ItemStack(m));
    }

    static int countCurrency(Player p, Material m) {
        int n = 0;
        for (ItemStack it : p.getInventory().getStorageContents()) if (isCurrency(it, m)) n += it.getAmount();
        return n;
    }

    /** Removes exactly n currency items from the player's inventory and returns them as stacks. */
    private static List<ItemStack> takeCurrency(Player p, Material m, int n) {
        PlayerInventory inv = p.getInventory();
        List<ItemStack> taken = new ArrayList<>();
        int left = n;
        for (int i = 0; i < 36 && left > 0; i++) {
            ItemStack it = inv.getItem(i);
            if (!isCurrency(it, m)) continue;
            int k = Math.min(left, it.getAmount());
            left -= k;
            if (k == it.getAmount()) inv.setItem(i, null);
            else {
                it.setAmount(it.getAmount() - k);
                inv.setItem(i, it);
            }
        }
        int total = n - left;
        while (total > 0) {
            int k = Math.min(total, m.getMaxStackSize());
            taken.add(new ItemStack(m, k));
            total -= k;
        }
        return taken;
    }

    /** Gives items; whatever does not fit goes to the player's auction box. Returns true when all fit. */
    private boolean give(Player p, List<ItemStack> items) {
        List<ItemStack> left = new ArrayList<>();
        for (ItemStack it : items) left.addAll(p.getInventory().addItem(it.clone()).values());
        if (!left.isEmpty()) store.addToBox(p.getUniqueId(), left);
        return left.isEmpty();
    }

    // ------------------------------------------------------------------ actions

    void buy(Player p, UUID id) {
        Store.Listing l = store.get(id);
        if (l == null) {
            msg(p, "Этот лот уже купили или сняли.");
            return;
        }
        if (l.seller().equals(p.getUniqueId())) return;
        if (l.expires() <= System.currentTimeMillis()) {
            msg(p, "Срок этого лота истёк.");
            return;
        }
        int have = countCurrency(p, l.priceType());
        if (have < l.priceAmount()) {
            msg(p, Component.text("Не хватает: нужно ").append(price(l.priceType(), l.priceAmount()))
                    .append(Component.text(", у тебя " + have + ". Считаются только обычные предметы (без имени и чар).")));
            p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6f, 1f);
            return;
        }
        List<ItemStack> payment = takeCurrency(p, l.priceType(), l.priceAmount());
        Store.Listing sold = store.sell(id, payment);   // the lot leaves the market and the payment goes to the seller
        if (sold == null) {                             // cannot happen on one thread, but never keep the money for nothing
            give(p, payment);
            return;
        }
        boolean fit = give(p, List.of(sold.item()));
        p.saveData();
        logTrade("BUY " + p.getName() + " <- " + sold.sellerName() + ": " + describe(sold.item()) + " for "
                + sold.priceAmount() + " " + sold.priceType().getKey().getKey());
        msg(p, Component.text("Куплено: ").append(items(sold.item())).append(Component.text(" за ")).append(price(sold.priceType(), sold.priceAmount()))
                .append(Component.text(fit ? "." : ". В инвентаре не хватило места, предмет в ящике: /ah box")));
        p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.6f);
        Player seller = Bukkit.getPlayer(sold.seller());
        if (seller != null) {
            seller.sendMessage(prefix().append(Component.text(p.getName() + " купил(а) твой лот: ", NamedTextColor.WHITE)).append(items(sold.item()))
                    .append(Component.text(". Выручка ", NamedTextColor.WHITE)).append(price(sold.priceType(), sold.priceAmount()))
                    .append(Component.text(" в ящике: ", NamedTextColor.WHITE))
                    .append(Component.text("/ah box", NamedTextColor.YELLOW).clickEvent(ClickEvent.runCommand("/ah box"))));
            seller.playSound(seller.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.7f, 1.4f);
        }
        refreshViewers();
    }

    void withdraw(Player p, UUID id) {
        Store.Listing l = store.get(id);
        if (l == null || !l.seller().equals(p.getUniqueId())) {
            msg(p, "Этого лота уже нет.");
            return;
        }
        store.remove(id);
        boolean fit = give(p, List.of(l.item()));
        p.saveData();
        logTrade("WITHDRAW " + p.getName() + ": " + describe(l.item()));
        msg(p, Component.text("Снято с продажи: ").append(items(l.item()))
                .append(Component.text(fit ? "." : ". Места не хватило, предмет в ящике: /ah box")));
        refreshViewers();
    }

    void adminRemove(Player admin, Store.Listing l) {
        if (store.remove(l.id()) == null) return;
        store.addToBox(l.seller(), List.of(l.item()));
        logTrade("ADMIN-REMOVE " + admin.getName() + " removed " + l.sellerName() + "'s " + describe(l.item()));
        msg(admin, "Лот снят, предмет вернулся в ящик продавца (" + l.sellerName() + ").");
        refreshViewers();
    }

    void takeFromBox(Player p, int index) {
        ItemStack it = store.takeFromBox(p.getUniqueId(), index);
        if (it == null) return;
        Map<Integer, ItemStack> left = p.getInventory().addItem(it.clone());
        if (!left.isEmpty()) {
            store.returnToBox(p.getUniqueId(), index, left.values().iterator().next());
            msg(p, "В инвентаре нет места.");
        }
        p.saveData();
        click(p);
    }

    void takeAll(Player p) {
        int taken = 0;
        while (store.boxSize(p.getUniqueId()) > 0) {
            ItemStack it = store.takeFromBox(p.getUniqueId(), 0);
            if (it == null) break;
            Map<Integer, ItemStack> left = p.getInventory().addItem(it.clone());
            if (!left.isEmpty()) {
                store.returnToBox(p.getUniqueId(), 0, left.values().iterator().next());
                msg(p, "В инвентаре закончилось место, остальное ждёт в ящике.");
                break;
            }
            taken++;
        }
        p.saveData();
        if (taken > 0) p.playSound(p.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.6f, 1.2f);
    }

    private void expire() {
        List<Store.Listing> gone = store.expire(System.currentTimeMillis());
        for (Store.Listing l : gone) {
            logTrade("EXPIRED " + l.sellerName() + ": " + describe(l.item()));
            Player p = Bukkit.getPlayer(l.seller());
            if (p != null) {
                msg(p, Component.text("Лот не продан за " + durationHours() + " ч и вернулся в ящик: ").append(items(l.item()))
                        .append(Component.text(". Забрать: /ah box")));
            }
        }
        if (!gone.isEmpty()) refreshViewers();
    }

    // ------------------------------------------------------------------ commands

    static boolean matches(Store.Listing l, String query) {
        String q = query.toLowerCase(Locale.ROOT);
        if (l.item().getType().getKey().getKey().contains(q)) return true;
        if (l.sellerName().toLowerCase(Locale.ROOT).contains(q)) return true;
        String name = PLAIN.serialize(l.item().effectiveName()).toLowerCase(Locale.ROOT);
        return name.contains(q);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("auction.admin")) return true;
            reloadConfig();
            sender.sendMessage("Auction: config reloaded");
            return true;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Only players can use the auction.");
            return true;
        }
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "" -> new Menus.Main(this, p, 0, null).open();
            case "sell", "продать" -> sell(p, args);
            case "my", "мои" -> new Menus.Mine(this, p).open();
            case "box", "ящик", "collect" -> new Menus.Box(this, p, 0).open();
            case "search", "поиск" -> {
                if (args.length < 2) {
                    msg(p, "Например: /ah search sword (по названию предмета или нику продавца)");
                    return true;
                }
                new Menus.Main(this, p, 0, String.join(" ", List.of(args).subList(1, args.length))).open();
            }
            default -> help(p);
        }
        return true;
    }

    private void help(Player p) {
        p.sendMessage(Component.text("━━ Аукцион ━━", Menus.GOLD));
        String[][] lines = {
                {"/ah", "открыть аукцион"},
                {"/ah sell <цена>", "продать предмет из руки за алмазы"},
                {"/ah sell <цена> <валюта>", "за другие предметы: emerald, iron_ingot, gold_ingot…"},
                {"/ah my", "мои лоты (снять с продажи)"},
                {"/ah box", "ящик: выручка, покупки и вернувшиеся лоты"},
                {"/ah search <слово>", "поиск по предмету или нику продавца"},
        };
        for (String[] l : lines) {
            p.sendMessage(Component.text(l[0], NamedTextColor.YELLOW).clickEvent(ClickEvent.suggestCommand(l[0].replaceAll(" <.*", " ")))
                    .append(Component.text(" — " + l[1], NamedTextColor.GRAY)));
        }
    }

    private void sell(Player p, String[] args) {
        if (args.length < 2) {
            msg(p, "Возьми предмет в руку и напиши: /ah sell <цена> [валюта]. Например: /ah sell 5 или /ah sell 32 iron_ingot");
            return;
        }
        int priceAmount;
        try {
            priceAmount = Integer.parseInt(args[1]);
        } catch (NumberFormatException e) {
            msg(p, "Цена — это число. Например: /ah sell 5");
            return;
        }
        int maxPrice = getConfig().getInt("max-price", 2304);
        if (priceAmount < 1 || priceAmount > maxPrice) {
            msg(p, "Цена от 1 до " + maxPrice + ".");
            return;
        }
        Material currency = Material.matchMaterial(args.length >= 3 ? args[2] : getConfig().getString("currency", "diamond"));
        if (currency == null || !currency.isItem() || currency.isAir()) {
            msg(p, "Не знаю такую валюту. Пиши как в игре: diamond, emerald, iron_ingot, gold_ingot…");
            return;
        }
        Set<String> allowed = Set.copyOf(getConfig().getStringList("currencies"));
        if (!allowed.isEmpty() && !allowed.contains(currency.getKey().getKey())) {
            msg(p, "Этой валютой платить нельзя. Можно: " + String.join(", ", allowed));
            return;
        }
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand.getType().isAir()) {
            msg(p, "Возьми в руку то, что хочешь продать.");
            return;
        }
        if (getConfig().getStringList("banned-items").contains(hand.getType().getKey().getKey())) {
            msg(p, "Этот предмет нельзя продавать на аукционе.");
            return;
        }
        if (p.getGameMode() == GameMode.CREATIVE && !p.hasPermission("auction.creative")) {
            msg(p, "В творческом режиме продавать нельзя.");
            return;
        }
        if (store.countBy(p.getUniqueId()) >= maxListings(p)) {
            msg(p, "У тебя уже " + maxListings(p) + " лотов. Сними какой-нибудь: /ah my");
            return;
        }
        ItemStack item = hand.clone();
        p.getInventory().setItemInMainHand(null);
        long now = System.currentTimeMillis();
        Store.Listing l = new Store.Listing(UUID.randomUUID(), p.getUniqueId(), p.getName(), item, currency, priceAmount,
                now, now + durationHours() * 3_600_000L);
        store.add(l);
        p.saveData();
        logTrade("SELL " + p.getName() + ": " + describe(item) + " for " + priceAmount + " " + currency.getKey().getKey());
        msg(p, Component.text("Выставлено: ").append(items(item)).append(Component.text(" за ")).append(price(currency, priceAmount))
                .append(Component.text(". Снять: /ah my")));
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.6f, 1.4f);
        if (getConfig().getBoolean("announce", true)) {
            Component news = prefix().append(Component.text(p.getName() + " выставил(а) ", NamedTextColor.GRAY)).append(items(item))
                    .append(Component.text(" за ", NamedTextColor.GRAY)).append(price(currency, priceAmount))
                    .append(Component.text(" — ", NamedTextColor.GRAY))
                    .append(Component.text("/ah", NamedTextColor.YELLOW).clickEvent(ClickEvent.runCommand("/ah")));
            for (Player o : Bukkit.getOnlinePlayers()) if (!o.equals(p)) o.sendMessage(news);
        }
        refreshViewers();
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        String last = args[args.length - 1].toLowerCase(Locale.ROOT);
        if (args.length == 1) {
            for (String s : List.of("sell", "my", "box", "search", "help")) if (s.startsWith(last)) out.add(s);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("sell")) {
            out.add("<цена>");
        } else if (args.length == 3 && args[0].equalsIgnoreCase("sell")) {
            List<String> allowed = getConfig().getStringList("currencies");
            for (String c : allowed.isEmpty() ? CURRENCIES : allowed) if (c.startsWith(last)) out.add(c);
        }
        return out;
    }

    /** For tests and admins: an inventory view is ours. */
    static boolean isMenu(Inventory inv) {
        return inv.getHolder(false) instanceof Menus.Menu;
    }
}
