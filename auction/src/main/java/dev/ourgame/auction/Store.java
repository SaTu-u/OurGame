package dev.ourgame.auction;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Everything the auction keeps: lots for sale and each player's box (bought items that did not fit, earnings,
 * expired and withdrawn lots). Every change is written to disk at once (temp file + atomic move), so a crash can
 * neither lose nor duplicate items. Only the server thread touches it.
 */
final class Store {

    /** One lot: an item for sale and its price in items. */
    record Listing(UUID id, UUID seller, String sellerName, ItemStack item, Material priceType, int priceAmount,
                   long created, long expires) {
    }

    private final File file;
    private final Logger log;
    private final Map<UUID, Listing> listings = new LinkedHashMap<>();
    private final Map<UUID, List<ItemStack>> boxes = new HashMap<>();

    Store(File file, Logger log) {
        this.file = file;
        this.log = log;
    }

    // ------------------------------------------------------------------ reading

    /** Lots, newest first. */
    List<Listing> listings() {
        List<Listing> out = new ArrayList<>(listings.values());
        out.sort(Comparator.comparingLong(Listing::created).reversed());
        return out;
    }

    Listing get(UUID id) {
        return listings.get(id);
    }

    int countBy(UUID seller) {
        int n = 0;
        for (Listing l : listings.values()) if (l.seller().equals(seller)) n++;
        return n;
    }

    List<ItemStack> box(UUID player) {
        List<ItemStack> b = boxes.get(player);
        return b == null ? List.of() : List.copyOf(b);
    }

    int boxSize(UUID player) {
        List<ItemStack> b = boxes.get(player);
        return b == null ? 0 : b.size();
    }

    // ------------------------------------------------------------------ changes (each one saved at once)

    void add(Listing l) {
        listings.put(l.id(), l);
        save();
    }

    /** Takes a lot off the market; null when it was already gone (bought, withdrawn or expired). */
    Listing remove(UUID id) {
        Listing l = listings.remove(id);
        if (l != null) save();
        return l;
    }

    /** A sale in one step: the lot leaves the market and the payment lands in the seller's box. */
    Listing sell(UUID id, List<ItemStack> payment) {
        Listing l = listings.remove(id);
        if (l == null) return null;
        boxes.computeIfAbsent(l.seller(), k -> new ArrayList<>()).addAll(payment);
        save();
        return l;
    }

    void addToBox(UUID player, List<ItemStack> items) {
        if (items.isEmpty()) return;
        List<ItemStack> b = boxes.computeIfAbsent(player, k -> new ArrayList<>());
        for (ItemStack it : items) if (it != null && !it.getType().isAir()) b.add(it.clone());
        save();
    }

    /** Takes one entry out of a box; null when it is no longer there. */
    ItemStack takeFromBox(UUID player, int index) {
        List<ItemStack> b = boxes.get(player);
        if (b == null || index < 0 || index >= b.size()) return null;
        ItemStack it = b.remove(index);
        if (b.isEmpty()) boxes.remove(player);
        save();
        return it;
    }

    /** Puts entries back that did not fit into the player's inventory. */
    void returnToBox(UUID player, int index, ItemStack left) {
        List<ItemStack> b = boxes.computeIfAbsent(player, k -> new ArrayList<>());
        b.add(Math.min(index, b.size()), left);
        save();
    }

    /** Lots whose time is up, taken off the market. */
    List<Listing> expire(long now) {
        List<Listing> out = new ArrayList<>();
        listings.values().removeIf(l -> {
            if (l.expires() > now) return false;
            out.add(l);
            return true;
        });
        for (Listing l : out) boxes.computeIfAbsent(l.seller(), k -> new ArrayList<>()).add(l.item().clone());
        if (!out.isEmpty()) save();
        return out;
    }

    // ------------------------------------------------------------------ disk

    void load() {
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection ls = y.getConfigurationSection("listings");
        if (ls != null) {
            for (String key : ls.getKeys(false)) {
                ConfigurationSection s = ls.getConfigurationSection(key);
                if (s == null) continue;
                try {
                    ItemStack item = decode(s.getString("item"));
                    Material price = Material.matchMaterial(s.getString("price-type", "DIAMOND"));
                    if (item == null || price == null) throw new IllegalArgumentException("bad item or price");
                    Listing l = new Listing(UUID.fromString(key), UUID.fromString(s.getString("seller")), s.getString("seller-name", "?"),
                            item, price, s.getInt("price-amount"), s.getLong("created"), s.getLong("expires"));
                    listings.put(l.id(), l);
                } catch (RuntimeException e) {
                    log.warning("Skipped a broken lot " + key + " in " + file.getName() + ": " + e.getMessage());
                }
            }
        }
        ConfigurationSection bs = y.getConfigurationSection("boxes");
        if (bs != null) {
            for (String key : bs.getKeys(false)) {
                List<ItemStack> items = new ArrayList<>();
                for (String s : bs.getStringList(key)) {
                    ItemStack it = decode(s);
                    if (it != null) items.add(it);
                }
                if (!items.isEmpty()) boxes.put(UUID.fromString(key), items);
            }
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        for (Listing l : listings.values()) {
            String k = "listings." + l.id();
            y.set(k + ".seller", l.seller().toString());
            y.set(k + ".seller-name", l.sellerName());
            y.set(k + ".item", encode(l.item()));
            y.set(k + ".price-type", l.priceType().name());
            y.set(k + ".price-amount", l.priceAmount());
            y.set(k + ".created", l.created());
            y.set(k + ".expires", l.expires());
        }
        for (Map.Entry<UUID, List<ItemStack>> e : boxes.entrySet()) {
            List<String> items = new ArrayList<>();
            for (ItemStack it : e.getValue()) items.add(encode(it));
            y.set("boxes." + e.getKey(), items);
        }
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try {
            y.save(tmp);
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.log(Level.SEVERE, "Could not save " + file.getName(), e);
        }
    }

    static String encode(ItemStack it) {
        return Base64.getEncoder().encodeToString(it.serializeAsBytes());
    }

    static ItemStack decode(String s) {
        if (s == null || s.isEmpty()) return null;
        try {
            return ItemStack.deserializeBytes(Base64.getDecoder().decode(s));
        } catch (RuntimeException e) {
            return null;
        }
    }
}
