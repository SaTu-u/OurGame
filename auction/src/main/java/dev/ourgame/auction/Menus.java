package dev.ourgame.auction;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** The chest menus. Every click in them is cancelled by AuctionPlugin and handed to click(). */
final class Menus {

    static final TextColor GOLD = TextColor.color(0xFFC94A);

    private Menus() {
    }

    abstract static class Menu implements InventoryHolder {
        final AuctionPlugin plugin;
        final Player viewer;
        Inventory inv;

        Menu(AuctionPlugin plugin, Player viewer) {
            this.plugin = plugin;
            this.viewer = viewer;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }

        abstract void render();

        abstract void click(int slot, ClickType type);

        void open() {
            render();
            viewer.openInventory(inv);
        }
    }

    // ------------------------------------------------------------------ item helpers

    static Component plain(String text, TextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    static ItemStack button(Material m, Component name, Component... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(name.decoration(TextDecoration.ITALIC, false));
        if (lore.length > 0) meta.lore(List.of(lore));
        it.setItemMeta(meta);
        return it;
    }

    static ItemStack filler() {
        ItemStack it = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = it.getItemMeta();
        meta.setHideTooltip(true);
        it.setItemMeta(meta);
        return it;
    }

    static Component price(Store.Listing l) {
        return Component.text(l.priceAmount() + " × ", GOLD).append(Component.translatable(l.priceType().translationKey(), GOLD))
                .decoration(TextDecoration.ITALIC, false);
    }

    static String timeLeft(long ms) {
        long min = Math.max(0, ms / 60000);
        if (min >= 60 * 24) return (min / (60 * 24)) + " д " + (min % (60 * 24)) / 60 + " ч";
        if (min >= 60) return (min / 60) + " ч " + (min % 60) + " мин";
        return Math.max(1, min) + " мин";
    }

    /** The lot as shown in the menu: the item itself with seller, price and time added under its own lore. */
    static ItemStack display(Store.Listing l, Player viewer, boolean admin, String action) {
        ItemStack it = l.item().clone();
        ItemMeta meta = it.getItemMeta();
        List<Component> lore = new ArrayList<>();
        List<Component> old = meta.lore();
        if (old != null) lore.addAll(old);
        lore.add(plain("────────────", NamedTextColor.DARK_GRAY));
        lore.add(plain("Продавец: ", NamedTextColor.GRAY).append(plain(l.sellerName(), NamedTextColor.WHITE)));
        lore.add(plain("Цена: ", NamedTextColor.GRAY).append(price(l)));
        lore.add(plain("Осталось: " + timeLeft(l.expires() - System.currentTimeMillis()), NamedTextColor.GRAY));
        lore.add(Component.empty());
        if (l.seller().equals(viewer.getUniqueId()) && action.equals("buy")) {
            lore.add(plain("Это твой лот (снять: «Мои лоты»)", NamedTextColor.YELLOW));
        } else {
            lore.add(plain(action.equals("buy") ? "▶ Нажми, чтобы купить" : "▶ Нажми, чтобы снять с продажи", NamedTextColor.GREEN));
        }
        if (admin && action.equals("buy")) lore.add(plain("Shift + ПКМ: снять лот (админ)", NamedTextColor.RED));
        meta.lore(lore);
        it.setItemMeta(meta);
        return it;
    }

    // ------------------------------------------------------------------ the market

    static final class Main extends Menu {
        int page;
        final String query;
        private final UUID[] slots = new UUID[45];

        Main(AuctionPlugin plugin, Player viewer, int page, String query) {
            super(plugin, viewer);
            this.page = page;
            this.query = query;
        }

        private List<Store.Listing> shown() {
            List<Store.Listing> all = plugin.store().listings();
            if (query == null) return all;
            List<Store.Listing> out = new ArrayList<>();
            for (Store.Listing l : all) if (AuctionPlugin.matches(l, query)) out.add(l);
            return out;
        }

        @Override
        void render() {
            List<Store.Listing> list = shown();
            int pages = Math.max(1, (list.size() + 44) / 45);
            page = Math.max(0, Math.min(page, pages - 1));
            if (inv == null) inv = Bukkit.createInventory(this, 54, Component.text(query == null ? "Аукцион" : "Аукцион · поиск: " + query));
            boolean admin = viewer.hasPermission("auction.admin");
            for (int i = 0; i < 45; i++) {
                int idx = page * 45 + i;
                if (idx < list.size()) {
                    Store.Listing l = list.get(idx);
                    slots[i] = l.id();
                    inv.setItem(i, display(l, viewer, admin, "buy"));
                } else {
                    slots[i] = null;
                    inv.setItem(i, null);
                }
            }
            for (int i = 45; i < 54; i++) inv.setItem(i, filler());
            if (page > 0) inv.setItem(45, button(Material.ARROW, plain("← Назад", NamedTextColor.WHITE)));
            if (page < pages - 1) inv.setItem(53, button(Material.ARROW, plain("Вперёд →", NamedTextColor.WHITE)));
            int mine = plugin.store().countBy(viewer.getUniqueId());
            inv.setItem(47, button(Material.BOOK, plain("Мои лоты (" + mine + "/" + plugin.maxListings(viewer) + ")", GOLD),
                    plain("Посмотреть и снять с продажи", NamedTextColor.GRAY)));
            inv.setItem(48, button(Material.OAK_SIGN, plain("Как продать", GOLD),
                    plain("Возьми предмет в руку и напиши:", NamedTextColor.GRAY),
                    plain("/ah sell <цена>", NamedTextColor.WHITE).append(plain("  — за алмазы", NamedTextColor.GRAY)),
                    plain("/ah sell <цена> <валюта>", NamedTextColor.WHITE).append(plain("  — за другое", NamedTextColor.GRAY)),
                    plain("например: /ah sell 32 iron_ingot", NamedTextColor.DARK_GRAY),
                    plain("Лот висит " + plugin.durationHours() + " ч, потом вернётся в ящик.", NamedTextColor.GRAY)));
            inv.setItem(49, button(Material.CLOCK, plain("Страница " + (page + 1) + " из " + pages, NamedTextColor.WHITE),
                    plain("Лотов: " + list.size(), NamedTextColor.GRAY), plain("Нажми, чтобы обновить", NamedTextColor.DARK_GRAY)));
            int box = plugin.store().boxSize(viewer.getUniqueId());
            inv.setItem(50, button(box > 0 ? Material.ENDER_CHEST : Material.CHEST, plain("Ящик: покупки и выручка (" + box + ")", GOLD),
                    plain("Сюда приходят оплата за проданное,", NamedTextColor.GRAY),
                    plain("купленное, что не влезло, и снятые лоты", NamedTextColor.GRAY)));
            inv.setItem(51, query == null
                    ? button(Material.COMPASS, plain("Поиск", NamedTextColor.WHITE), plain("/ah search <слово>", NamedTextColor.GRAY),
                    plain("например: /ah search sword", NamedTextColor.DARK_GRAY))
                    : button(Material.BARRIER, plain("Сбросить поиск «" + query + "»", NamedTextColor.RED)));
        }

        @Override
        void click(int slot, ClickType type) {
            if (slot < 45) {
                UUID id = slots[slot];
                if (id == null) return;
                Store.Listing l = plugin.store().get(id);
                if (l == null) {
                    plugin.msg(viewer, "Этот лот уже купили или сняли.");
                    render();
                    return;
                }
                if (type == ClickType.SHIFT_RIGHT && viewer.hasPermission("auction.admin")) {
                    plugin.adminRemove(viewer, l);
                    return;
                }
                if (l.seller().equals(viewer.getUniqueId())) {
                    plugin.msg(viewer, "Это твой лот. Снять его можно в «Мои лоты».");
                    return;
                }
                plugin.reopen(viewer, new Confirm(plugin, viewer, l.id(), page, query));
                return;
            }
            switch (slot) {
                case 45 -> {
                    page--;
                    render();
                }
                case 53 -> {
                    page++;
                    render();
                }
                case 47 -> plugin.reopen(viewer, new Mine(plugin, viewer));
                case 49 -> render();
                case 50 -> plugin.reopen(viewer, new Box(plugin, viewer, 0));
                case 51 -> {
                    if (query != null) plugin.reopen(viewer, new Main(plugin, viewer, 0, null));
                }
                default -> {
                }
            }
            plugin.click(viewer);
        }
    }

    // ------------------------------------------------------------------ buying

    static final class Confirm extends Menu {
        final UUID id;
        final int backPage;
        final String backQuery;

        Confirm(AuctionPlugin plugin, Player viewer, UUID id, int backPage, String backQuery) {
            super(plugin, viewer);
            this.id = id;
            this.backPage = backPage;
            this.backQuery = backQuery;
        }

        @Override
        void render() {
            if (inv == null) inv = Bukkit.createInventory(this, 27, Component.text("Купить этот лот?"));
            for (int i = 0; i < 27; i++) inv.setItem(i, filler());
            Store.Listing l = plugin.store().get(id);
            if (l == null) return;
            int have = AuctionPlugin.countCurrency(viewer, l.priceType());
            Component pay = plain("Заплатить: ", NamedTextColor.GRAY).append(price(l));
            Component has = plain("У тебя: " + have, have >= l.priceAmount() ? NamedTextColor.GREEN : NamedTextColor.RED);
            for (int s : new int[]{10, 11, 12}) inv.setItem(s, button(Material.LIME_STAINED_GLASS_PANE, plain("✔ Купить", NamedTextColor.GREEN), pay, has));
            for (int s : new int[]{14, 15, 16}) inv.setItem(s, button(Material.RED_STAINED_GLASS_PANE, plain("✘ Отмена", NamedTextColor.RED)));
            ItemStack shown = l.item().clone();
            ItemMeta meta = shown.getItemMeta();
            List<Component> lore = new ArrayList<>();
            if (meta.lore() != null) lore.addAll(meta.lore());
            lore.add(plain("────────────", NamedTextColor.DARK_GRAY));
            lore.add(plain("Продавец: ", NamedTextColor.GRAY).append(plain(l.sellerName(), NamedTextColor.WHITE)));
            lore.add(plain("Цена: ", NamedTextColor.GRAY).append(price(l)));
            meta.lore(lore);
            shown.setItemMeta(meta);
            inv.setItem(13, shown);
        }

        @Override
        void click(int slot, ClickType type) {
            if (slot == 10 || slot == 11 || slot == 12) {
                plugin.buy(viewer, id);
                plugin.reopen(viewer, new Main(plugin, viewer, backPage, backQuery));
            } else if (slot == 14 || slot == 15 || slot == 16) {
                plugin.click(viewer);
                plugin.reopen(viewer, new Main(plugin, viewer, backPage, backQuery));
            }
        }
    }

    // ------------------------------------------------------------------ own lots

    static final class Mine extends Menu {
        private final UUID[] slots = new UUID[45];

        Mine(AuctionPlugin plugin, Player viewer) {
            super(plugin, viewer);
        }

        @Override
        void render() {
            if (inv == null) inv = Bukkit.createInventory(this, 54, Component.text("Аукцион · мои лоты"));
            List<Store.Listing> mine = new ArrayList<>();
            for (Store.Listing l : plugin.store().listings()) if (l.seller().equals(viewer.getUniqueId())) mine.add(l);
            for (int i = 0; i < 45; i++) {
                if (i < mine.size()) {
                    slots[i] = mine.get(i).id();
                    inv.setItem(i, display(mine.get(i), viewer, false, "withdraw"));
                } else {
                    slots[i] = null;
                    inv.setItem(i, null);
                }
            }
            for (int i = 45; i < 54; i++) inv.setItem(i, filler());
            inv.setItem(45, button(Material.ARROW, plain("← К аукциону", NamedTextColor.WHITE)));
            int box = plugin.store().boxSize(viewer.getUniqueId());
            inv.setItem(50, button(box > 0 ? Material.ENDER_CHEST : Material.CHEST, plain("Ящик: покупки и выручка (" + box + ")", GOLD)));
            if (mine.isEmpty()) {
                inv.setItem(22, button(Material.PAPER, plain("У тебя нет лотов", NamedTextColor.GRAY),
                        plain("Возьми предмет в руку: /ah sell <цена>", NamedTextColor.GRAY)));
            }
        }

        @Override
        void click(int slot, ClickType type) {
            if (slot < 45) {
                UUID id = slots[slot];
                if (id == null) return;
                plugin.withdraw(viewer, id);
                render();
            } else if (slot == 45) {
                plugin.reopen(viewer, new Main(plugin, viewer, 0, null));
            } else if (slot == 50) {
                plugin.reopen(viewer, new Box(plugin, viewer, 0));
            }
        }
    }

    // ------------------------------------------------------------------ the box

    static final class Box extends Menu {
        int page;

        Box(AuctionPlugin plugin, Player viewer, int page) {
            super(plugin, viewer);
            this.page = page;
        }

        @Override
        void render() {
            if (inv == null) inv = Bukkit.createInventory(this, 54, Component.text("Аукцион · ящик"));
            List<ItemStack> box = plugin.store().box(viewer.getUniqueId());
            int pages = Math.max(1, (box.size() + 44) / 45);
            page = Math.max(0, Math.min(page, pages - 1));
            for (int i = 0; i < 45; i++) {
                int idx = page * 45 + i;
                inv.setItem(i, idx < box.size() ? box.get(idx) : null);
            }
            for (int i = 45; i < 54; i++) inv.setItem(i, filler());
            inv.setItem(45, button(Material.ARROW, plain("← К аукциону", NamedTextColor.WHITE)));
            if (page > 0) inv.setItem(46, button(Material.ARROW, plain("← Страница " + page, NamedTextColor.WHITE)));
            if (page < pages - 1) inv.setItem(53, button(Material.ARROW, plain("Страница " + (page + 2) + " →", NamedTextColor.WHITE)));
            inv.setItem(49, box.isEmpty()
                    ? button(Material.PAPER, plain("Ящик пуст", NamedTextColor.GRAY))
                    : button(Material.HOPPER, plain("Забрать всё", NamedTextColor.GREEN),
                    plain("Или нажми на отдельный предмет", NamedTextColor.GRAY)));
        }

        @Override
        void click(int slot, ClickType type) {
            if (slot < 45) {
                plugin.takeFromBox(viewer, page * 45 + slot);
                render();
            } else if (slot == 49) {
                plugin.takeAll(viewer);
                render();
            } else if (slot == 45) {
                plugin.reopen(viewer, new Main(plugin, viewer, 0, null));
            } else if (slot == 46) {
                page--;
                render();
            } else if (slot == 53) {
                page++;
                render();
            }
        }
    }

    static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
