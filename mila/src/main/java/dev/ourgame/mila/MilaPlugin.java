package dev.ourgame.mila;

import io.papermc.paper.datacomponent.item.ResolvableProfile;
import io.papermc.paper.event.entity.EntityPortalReadyEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/** Mila: every player can call their own companion with /mila. She is a Mannequin with a skin from the server resource pack. */
public final class MilaPlugin extends JavaPlugin implements Listener, TabExecutor {

    static final TextColor PINK = TextColor.color(0xFF7EB6);
    private static final List<String> SUBCOMMANDS = List.of("help", "follow", "stay", "stop", "chest", "mine", "chop", "farm",
            "hunt", "guard", "fish", "collect", "deposit", "fetch", "light", "give", "bag", "gift", "hug", "kiss", "info", "name", "bye");
    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("позвать", "call"), Map.entry("иди", "follow"), Map.entry("следуй", "follow"),
            Map.entry("жди", "stay"), Map.entry("стой", "stay"), Map.entry("обнять", "hug"),
            Map.entry("поцеловать", "kiss"), Map.entry("подарок", "gift"), Map.entry("подарить", "gift"),
            Map.entry("рюкзак", "bag"), Map.entry("инфо", "info"), Map.entry("имя", "name"),
            Map.entry("пока", "bye"), Map.entry("помощь", "help"), Map.entry("стоп", "stop"),
            Map.entry("сундук", "chest"), Map.entry("копать", "mine"), Map.entry("добыть", "mine"),
            Map.entry("рубить", "chop"), Map.entry("ферма", "farm"), Map.entry("охота", "hunt"),
            Map.entry("охранять", "guard"), Map.entry("рыбачить", "fish"), Map.entry("рыбалка", "fish"),
            Map.entry("собрать", "collect"), Map.entry("выложить", "deposit"), Map.entry("принести", "fetch"),
            Map.entry("свет", "light"), Map.entry("дать", "give"), Map.entry("отдать", "give"), Map.entry("факелы", "light"), Map.entry("ресурсы", "resources"));

    private final Map<UUID, Companion> companions = new HashMap<>();
    private NamespacedKey ownerKey;
    private Settings settings;
    private ResolvableProfile profile;
    private ResolvableProfile fallbackProfile;
    /** Players whose client reported the server resource pack as loaded: they see her own skin. */
    private final Set<UUID> withPack = new HashSet<>();
    private File playersDir;
    private long tick;
    private boolean tickErrorLogged;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        ownerKey = new NamespacedKey(this, "owner");
        playersDir = new File(getDataFolder(), "players");
        if (!playersDir.isDirectory() && !playersDir.mkdirs()) getLogger().warning("Could not create " + playersDir);
        loadSettings();
        getServer().getPluginManager().registerEvents(this, this);
        PluginCommand cmd = getCommand("mila");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }
        for (World w : Bukkit.getWorlds()) {
            for (Mannequin m : w.getEntitiesByClass(Mannequin.class)) if (isCompanion(m)) m.remove();
        }
        for (Player p : Bukkit.getOnlinePlayers()) companion(p);
        getServer().getScheduler().runTaskTimer(this, this::tickAll, 1L, 1L);
    }

    @Override
    public void onDisable() {
        for (Companion c : companions.values()) {
            c.closeBagViews();
            c.despawnEntity();
            c.save();
        }
        companions.clear();
    }

    private void loadSettings() {
        reloadConfig();
        settings = Settings.load(getConfig(), getLogger());
        profile = ResolvableProfile.resolvableProfile()
                .skinPatch(p -> p.body(settings.texture()).model(settings.model()))
                .build();
        fallbackProfile = settings.fallbackTexture() == null ? null : ResolvableProfile.resolvableProfile()
                .skinPatch(p -> p.body(settings.fallbackTexture()).model(settings.model()))
                .build();
    }

    /** The built-in skin shown to players without the server resource pack; null when that is turned off. */
    ResolvableProfile fallbackProfile() {
        return fallbackProfile;
    }

    /** Shows each player the entity with the skin their client can draw, and hides the other one. */
    void applyVisibility(Companion c) {
        for (Player viewer : Bukkit.getOnlinePlayers()) applyVisibility(c, viewer);
    }

    private void applyVisibility(Companion c, Player viewer) {
        boolean ownSkin = fallbackProfile == null || withPack.contains(viewer.getUniqueId());
        Player owner = Bukkit.getPlayer(c.owner);
        if (owner != null && !viewer.equals(owner) && !viewer.canSee(owner)) {   // vanished owner: hide her too
            if (c.entity != null && c.entity.isValid()) viewer.hideEntity(this, c.entity);
            if (c.twin != null && c.twin.isValid()) viewer.hideEntity(this, c.twin);
            return;
        }
        // visibility is switched both ways explicitly, so turning the fallback skin off and on with /mila reload works too
        if (c.entity != null && c.entity.isValid() && c.entity.isVisibleByDefault() == (fallbackProfile != null)) {
            c.entity.setVisibleByDefault(fallbackProfile == null);
        }
        if (c.entity != null && c.entity.isValid()) {
            if (ownSkin) viewer.showEntity(this, c.entity);
            else viewer.hideEntity(this, c.entity);
        }
        if (c.twin != null && c.twin.isValid()) {
            if (ownSkin) viewer.hideEntity(this, c.twin);
            else viewer.showEntity(this, c.twin);
        }
    }

    @EventHandler
    public void onPackStatus(PlayerResourcePackStatusEvent event) {
        Player p = event.getPlayer();
        switch (event.getStatus()) {
            case SUCCESSFULLY_LOADED -> withPack.add(p.getUniqueId());
            case DECLINED, FAILED_DOWNLOAD, FAILED_RELOAD, INVALID_URL, DISCARDED -> withPack.remove(p.getUniqueId());
            default -> {
                return;
            }
        }
        for (Companion c : companions.values()) applyVisibility(c, p);
    }

    Settings settings() {
        return settings;
    }

    private java.lang.reflect.Method authCheck;
    private Object authApi;
    private boolean authLookedUp;

    /**
     * With AuthMe (offline-mode servers) anyone can join under any name, so her owner counts only after /login:
     * until then she does not appear and does not obey.
     */
    boolean authed(Player p) {
        if (!authLookedUp) {
            authLookedUp = true;
            org.bukkit.plugin.Plugin am = Bukkit.getPluginManager().getPlugin("AuthMe");
            if (am != null && am.isEnabled()) {
                try {
                    Class<?> api = Class.forName("fr.xephi.authme.api.v3.AuthMeApi", true, am.getClass().getClassLoader());
                    authApi = api.getMethod("getInstance").invoke(null);
                    authCheck = api.getMethod("isAuthenticated", Player.class);
                    getLogger().info("AuthMe found: companions appear after /login");
                } catch (ReflectiveOperationException | LinkageError e) {
                    getLogger().warning("AuthMe is installed but its API could not be used: " + e);
                }
            }
        }
        if (authCheck == null) return true;
        try {
            return Boolean.TRUE.equals(authCheck.invoke(authApi, p));
        } catch (ReflectiveOperationException e) {
            return true;
        }
    }

    /** Blocks she must not break or place for this owner: outside the world border, or vanilla spawn protection. */
    boolean protectedBlock(Block b, Player owner) {
        World w = b.getWorld();
        if (!w.getWorldBorder().isInside(b.getLocation().add(0.5, 0, 0.5))) return true;
        int r = getServer().getSpawnRadius();
        if (r > 0 && owner != null && !owner.isOp() && w.equals(Bukkit.getWorlds().get(0)) && !Bukkit.getOperators().isEmpty()) {
            Location s = w.getSpawnLocation();
            return Math.max(Math.abs(b.getX() - s.getBlockX()), Math.abs(b.getZ() - s.getBlockZ())) <= r;
        }
        return false;
    }

    ResolvableProfile profile() {
        return profile;
    }

    NamespacedKey ownerKey() {
        return ownerKey;
    }

    long tick() {
        return tick;
    }

    private Companion companion(Player p) {
        return companions.computeIfAbsent(p.getUniqueId(),
                id -> new Companion(this, new File(playersDir, id + ".yml"), id, p.getName()));
    }

    boolean isCompanion(Entity e) {
        return e instanceof Mannequin && e.getPersistentDataContainer().has(ownerKey, PersistentDataType.STRING);
    }

    /** The online owner's companion for one of our mannequins; null (and the stray entity is removed) otherwise. */
    private Companion companionOf(Entity e) {
        String id = e.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        Companion c = null;
        try {
            c = id == null ? null : companions.get(UUID.fromString(id));
        } catch (IllegalArgumentException ignored) {
        }
        if (c == null || !c.owns(e)) {
            e.remove();
            return null;
        }
        return c;
    }

    /** Nanoseconds of path searching all companions may still use this tick. */
    private long pathBudgetLeft;

    /** A slice for one search: at most 2 ms, and never more than what is left of the per-tick budget. */
    long pathBudget() {
        return Math.min(2_000_000L, pathBudgetLeft);
    }

    void usePathBudget(long nanos) {
        pathBudgetLeft -= nanos;
    }

    private void tickAll() {
        tick++;
        pathBudgetLeft = settings.pathBudgetMs() * 1_000_000L;
        for (Companion c : new ArrayList<>(companions.values())) {
            Player p = Bukkit.getPlayer(c.owner);
            if (p == null) continue;
            try {
                c.tick(p, tick);
            } catch (Exception ex) {
                if (!tickErrorLogged) {
                    tickErrorLogged = true;
                    getLogger().log(Level.WARNING, "Companion tick failed (logged once)", ex);
                }
            }
        }
        if (tick % 6000 == 0) for (Companion c : companions.values()) c.save();
        if (tick % 40 == 0) {
            for (Companion c : companions.values()) {
                Player p = Bukkit.getPlayer(c.owner);
                if (p != null && c.isSpawned() && !authed(p)) c.despawnEntity();   // /logout
                applyVisibility(c);
            }
        }
    }

    // ------------------------------------------------------------------ command

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "call" : args[0].toLowerCase(Locale.ROOT);
        sub = ALIASES.getOrDefault(sub, sub);
        if (sub.equals("reload")) {
            if (!sender.hasPermission("mila.admin")) {
                sender.sendMessage(Component.text("Нет прав.", NamedTextColor.RED));
                return true;
            }
            loadSettings();
            for (Companion c : companions.values()) {
                c.updateLook();
                c.syncTwin();
                applyVisibility(c);
            }
            sender.sendMessage(Component.text("Mila: config reloaded", NamedTextColor.GREEN));
            return true;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Only players have a companion. Admin: /mila reload");
            return true;
        }
        if (!authed(p)) {
            p.sendMessage(Component.text("Сначала войди в аккаунт: /login", NamedTextColor.RED));
            return true;
        }
        Companion c = companion(p);
        c.ownerName = p.getName();
        switch (sub) {
            case "call" -> c.call(p);
            case "follow" -> c.follow(p);
            case "stay" -> c.stay(p);
            case "hug" -> c.request(p, Companion.Action.HUG);
            case "kiss" -> c.request(p, Companion.Action.KISS);
            case "gift" -> c.gift(p, true);
            case "bag" -> c.openBag(p);
            case "info" -> c.info(p);
            case "name" -> {
                if (args.length < 2) p.sendMessage(Component.text("Пример: /mila name Lily", NamedTextColor.GRAY));
                else c.rename(p, String.join(" ", List.of(args).subList(1, args.length)));
            }
            case "bye" -> c.dismiss(p);
            case "stop" -> {
                if (c.task == null) Companion.hint(p, c.name + " сейчас ничем не занята.");
                else {
                    c.endTask(null, null);
                    c.say(p, "Хорошо, остановилась.");
                }
            }
            case "chest" -> {
                Block b = Companion.lookedAtChest(p);
                if (b == null) Companion.hint(p, "Посмотри на сундук (или бочку), который можно открыть, и повтори /mila chest.");
                else {
                    c.chest = b.getLocation();
                    c.save();
                    c.say(p, "Запомнила этот сундук! Буду носить добычу сюда.");
                }
            }
            case "resources" -> p.sendMessage(resourcesLine());
            case "light" -> c.setLight(p, args.length < 2 ? null : args[1]);
            case "give" -> c.giveHeld(p);
            case "mine", "chop", "farm", "hunt", "guard", "fish", "collect", "deposit", "fetch" -> work(p, c, sub, args);
            default -> help(p, c);
        }
        return true;
    }

    private static int number(String[] args, int i, int def) {
        if (args.length <= i) return def;
        try {
            return Math.max(1, Math.min(1000, Integer.parseInt(args[i])));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private Component resourcesLine() {
        StringBuilder sb = new StringBuilder();
        for (Resources.Resource r : Resources.ALL) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(r.id()).append(" (").append(r.label()).append(")");
        }
        return Component.text("Что можно добывать: ", PINK).append(Component.text(sb.toString(), NamedTextColor.GRAY));
    }

    /** Starts a job. Each one checks what it needs (a chest, tools in her bag) and explains what is missing. */
    private void work(Player p, Companion c, String sub, String[] args) {
        if (!c.requireOut(p)) return;
        if (!c.entity.getWorld().equals(p.getWorld()) || c.entity.getLocation().distance(p.getLocation()) > 32) {
            Companion.hint(p, c.name + " далеко. Позови её (/mila) и дай задание рядом с ней."
                    + (c.task != null ? " Сейчас она " + c.task.title + "." : ""));
            return;
        }
        switch (sub) {
            case "mine" -> {
                if (args.length < 2) {
                    Companion.hint(p, "Например: /mila mine iron 20  (что копать, сколько штук)");
                    p.sendMessage(resourcesLine());
                    return;
                }
                Resources.Resource r = Resources.find(args[1]);
                int n = number(args, 2, 16);
                if (r == null || n < 0) {
                    Companion.hint(p, "Не знаю такого ресурса. Пример: /mila mine iron 20");
                    p.sendMessage(resourcesLine());
                    return;
                }
                if (!Mining.canHarvestAll(c.bag, r.blocks())) {
                    c.say(p, r.needsPickaxe() && c.count(it -> it.getType().name().endsWith("_PICKAXE")) == 0
                            ? "Мне нужна кирка! Дай её мне: возьми в руку и /mila give"
                            : "Этой киркой " + r.label() + " не добыть, нужна получше (для железа — каменная, для алмазов — железная).");
                    return;
                }
                Location chest = c.workChest(p, true);
                if (chest == null) return;
                c.startTask(p, new MineTask(c, "добывает " + r.label(), r.label(), r.genitive(), r.blocks(), n, chest, false));
            }
            case "chop" -> {
                int n = number(args, 1, 16);
                if (n < 0) {
                    Companion.hint(p, "Например: /mila chop 32");
                    return;
                }
                Location chest = c.workChest(p, true);
                if (chest == null) return;
                if (c.count(it -> it.getType().name().endsWith("_AXE")) == 0) Companion.hint(p, "С топором в рюкзаке она рубит быстрее.");
                c.startTask(p, new MineTask(c, "рубит деревья", "дерево", "деревьев", Resources.logs(), n, chest, true));
            }
            case "farm" -> {
                int radius = Math.min(24, number(args, 1, 12));
                if (radius < 0) {
                    Companion.hint(p, "Например: /mila farm 12  (радиус фермы вокруг неё)");
                    return;
                }
                Location chest = c.workChest(p, true);
                if (chest == null) return;
                c.startTask(p, new FarmTask(c, radius, chest));
            }
            case "hunt" -> {
                EntityType type = null;
                int amountArg = 1;
                if (args.length >= 2 && !args[1].matches("\\d+")) {
                    String name = args[1].toLowerCase(Locale.ROOT);
                    if (!name.equals("monsters") && !name.equals("монстры") && !name.equals("мобы")) {
                        type = HuntTask.NAMES.get(name);
                        if (type == null) {
                            try {
                                type = EntityType.valueOf(name.toUpperCase(Locale.ROOT));
                            } catch (IllegalArgumentException ignored) {
                            }
                        }
                        if (type == null || !(HuntTask.GAME.contains(type) || (type.getEntityClass() != null
                                && org.bukkit.entity.Enemy.class.isAssignableFrom(type.getEntityClass())))) {
                            Companion.hint(p, "На кого охотиться: monsters, cow, pig, chicken, sheep, rabbit, zombie, skeleton, spider…");
                            return;
                        }
                    }
                    amountArg = 2;
                }
                int n = number(args, amountArg, 5);
                if (n < 0) {
                    Companion.hint(p, "Например: /mila hunt cow 3");
                    return;
                }
                Location chest = c.workChest(p, false);
                c.startTask(p, new HuntTask(c, "охотится на " + HuntTask.typeName(type), type, n, chest, false, 24));
            }
            case "guard" -> {
                int radius = Math.min(24, number(args, 1, 12));
                if (radius < 0) {
                    Companion.hint(p, "Например: /mila guard 12");
                    return;
                }
                c.startTask(p, new HuntTask(c, "охраняет", null, Integer.MAX_VALUE, null, true, radius));
            }
            case "fish" -> {
                int n = number(args, 1, 10);
                if (n < 0) {
                    Companion.hint(p, "Например: /mila fish 10");
                    return;
                }
                if (c.count(it -> it.getType() == Material.FISHING_ROD) == 0) {
                    c.say(p, "Мне нужна удочка! Положи её в мой рюкзак: /mila bag");
                    return;
                }
                c.startTask(p, new FishTask(c, n, c.workChest(p, false)));
            }
            case "collect" -> c.startTask(p, new Chores.Collect(c, Math.min(24, Math.max(4, number(args, 1, 12)))));
            case "deposit" -> {
                if (c.count(it -> !Mining.isEquipment(it)) == 0) {
                    Companion.hint(p, "В рюкзаке нечего выкладывать.");
                    return;
                }
                Location chest = c.workChest(p, true);
                if (chest != null) c.startTask(p, new Chores.Deposit(c, chest));
            }
            case "fetch" -> {
                if (args.length < 2) {
                    Companion.hint(p, "Например: /mila fetch iron_ingot 16  (что принести из сундука и сколько)");
                    return;
                }
                Material m = Material.matchMaterial(args[1]);
                int n = number(args, 2, 1);
                if (m == null || !m.isItem() || n < 0) {
                    Companion.hint(p, "Не знаю такого предмета. Пиши как в игре: iron_ingot, bread, oak_log…");
                    return;
                }
                Location chest = c.workChest(p, true);
                if (chest != null) c.startTask(p, new Chores.Fetch(c, chest, m, n));
            }
            default -> {
            }
        }
    }

    /** Every command with a short description; a click puts the command into the chat line. */
    private void help(Player p, Companion c) {
        p.sendMessage(Component.text("━━ " + c.name + ": все команды ━━", PINK));
        String[][] lines = {
                {"#", "Основное"},
                {"/mila", "позвать её (раз в " + settings.callCooldown() + " с)"},
                {"/mila follow", "ходить за тобой"},
                {"/mila stay", "ждать на месте"},
                {"/mila stop", "бросить текущее дело"},
                {"/mila bag", "рюкзак на " + Companion.BAG_SIZE + " слотов: инструменты, удочка, факелы (или Shift+ПКМ)"},
                {"/mila give", "отдать ей то, что в руке (кирку, меч, удочку, факелы)"},
                {"/mila info", "отношения, текущее дело, сундук"},
                {"/mila bye", "отпустить отдыхать"},
                {"#", "Работа (добыча несёт в сундук, на который ты смотришь)"},
                {"/mila chest", "запомнить сундук, на который смотришь"},
                {"/mila mine <ресурс> [кол-во]", "копать: iron, coal, diamond… (/mila resources)"},
                {"/mila chop [кол-во]", "рубить деревья и сажать саженцы"},
                {"/mila farm [радиус]", "собирать урожай, сажать заново, засеивать грядки"},
                {"/mila hunt [моб] [кол-во]", "охотиться: monsters, cow, pig, chicken…"},
                {"/mila guard [радиус]", "охранять это место от монстров"},
                {"/mila fish [кол-во]", "рыбачить (нужна удочка)"},
                {"/mila collect [радиус]", "собрать валяющиеся предметы"},
                {"/mila deposit", "выложить рюкзак в сундук"},
                {"/mila fetch <предмет> [кол-во]", "принести предмет из сундука"},
                {"/mila light [on|off]", "ставить факелы в тёмных местах"},
                {"#", "Вместе"},
                {"/mila gift", "подарить то, что в руке"},
                {"/mila hug", "обнять (отношения от " + settings.hugAt() + ")"},
                {"/mila kiss", "поцеловать в щёчку (от " + settings.kissAt() + ")"},
                {"/mila name <имя>", "переименовать"},
        };
        for (String[] l : lines) {
            if (l[0].equals("#")) {
                p.sendMessage(Component.text(l[1], NamedTextColor.GOLD));
                continue;
            }
            String suggest = l[0].replaceAll(" [<\\[].*", " ").trim() + (l[0].contains(" <") || l[0].contains(" [") ? " " : "");
            p.sendMessage(Component.text(l[0], NamedTextColor.YELLOW)
                    .clickEvent(net.kyori.adventure.text.event.ClickEvent.suggestCommand(suggest))
                    .hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(Component.text("Нажми, чтобы вставить команду")))
                    .append(Component.text(" — " + l[1], NamedTextColor.GRAY)));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            for (String s : SUBCOMMANDS) if (s.startsWith(prefix)) out.add(s);
            if ("resources".startsWith(prefix)) out.add("resources");
            if (sender.hasPermission("mila.admin") && "reload".startsWith(prefix)) out.add("reload");
            return out;
        }
        String sub = ALIASES.getOrDefault(args[0].toLowerCase(Locale.ROOT), args[0].toLowerCase(Locale.ROOT));
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        if (args.length == 2 && sub.equals("mine")) {
            for (Resources.Resource r : Resources.ALL) if (r.id().startsWith(prefix)) out.add(r.id());
        } else if (args.length == 2 && sub.equals("hunt")) {
            for (String s : List.of("monsters", "cow", "pig", "chicken", "sheep", "rabbit", "zombie", "skeleton", "spider")) {
                if (s.startsWith(prefix)) out.add(s);
            }
        } else if (args.length == 2 && sub.equals("fetch")) {
            for (Material m : Material.values()) {
                if (m.isItem() && !m.isLegacy() && m.getKey().getKey().startsWith(prefix)) out.add(m.getKey().getKey());
                if (out.size() > 40) break;
            }
        }
        return out;
    }

    /** Monsters and animals she killed while hunting or guarding drop into her bag. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onKill(EntityDeathEvent event) {
        if (isCompanion(event.getEntity())) return;
        if (!(event.getEntity().getLastDamageCause() instanceof EntityDamageByEntityEvent by) || !isCompanion(by.getDamager())) return;
        Companion c = companionOf(by.getDamager());
        if (c == null || !(c.task instanceof HuntTask hunt)) return;
        List<org.bukkit.inventory.ItemStack> left = c.addToBag(event.getDrops());
        event.getDrops().clear();
        event.getDrops().addAll(left);
        hunt.killed(event.getEntity());
    }

    // ------------------------------------------------------------------ players

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        withPack.remove(p.getUniqueId());
        for (Companion other : companions.values()) applyVisibility(other, p);
        Companion c = companion(p);
        c.ownerName = p.getName();
        if (c.out) {
            c.spawnNotBefore = tick + 40;
            c.greetOnSpawn = c.mode == Companion.Mode.FOLLOW;
            if (c.mode == Companion.Mode.STAY) {
                Bukkit.getScheduler().runTaskLater(this, () -> {
                    if (p.isOnline()) c.say(p, "Я жду тебя на прежнем месте ❤");
                }, 40L);
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lastClick.remove(event.getPlayer().getUniqueId());
        withPack.remove(event.getPlayer().getUniqueId());
        Companion c = companions.remove(event.getPlayer().getUniqueId());
        if (c == null) return;
        c.despawnEntity();
        c.save();
    }

    @EventHandler
    public void onOwnerDeath(PlayerDeathEvent event) {
        Companion c = companions.get(event.getEntity().getUniqueId());
        if (c != null && c.isSpawned()) c.say(event.getEntity(), "Нет! {player}, я буду ждать тебя!");
    }

    // ------------------------------------------------------------------ the companion entity

    /*
     * Paper 26.2 fires PlayerInteractAtEntityEvent first for every entity and skips PlayerInteractEntityEvent when the
     * first one is cancelled, so a right click is handled in whichever of the two arrives (once per player and tick).
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEntityEvent event) {
        handleClick(event.getPlayer(), event.getRightClicked(), event.getHand());
        if (isCompanion(event.getRightClicked())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInteractAt(PlayerInteractAtEntityEvent event) {
        handleClick(event.getPlayer(), event.getRightClicked(), event.getHand());
        if (isCompanion(event.getRightClicked())) event.setCancelled(true);
    }

    private final Map<UUID, Long> lastClick = new HashMap<>();

    private void handleClick(Player p, Entity clicked, EquipmentSlot hand) {
        if (settings.debug()) getLogger().info("click: " + p.getName() + " -> " + clicked.getType() + " hand " + hand);
        if (!isCompanion(clicked) || hand != EquipmentSlot.HAND || !authed(p)) return;
        Long last = lastClick.put(p.getUniqueId(), tick);
        if (last != null && last == tick) return;
        Companion c = companionOf(clicked);
        if (c == null) return;
        if (p.getUniqueId().equals(c.owner)) c.clickedByOwner(p);
        else c.clickedByStranger(p);
    }

    /** She cannot be hurt. /kill and the void still remove her; she then comes back to her owner. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onDamage(EntityDamageEvent event) {
        if (!isCompanion(event.getEntity())) return;
        EntityDamageEvent.DamageCause cause = event.getCause();
        if (cause == EntityDamageEvent.DamageCause.KILL || cause == EntityDamageEvent.DamageCause.VOID) return;
        event.setCancelled(true);
        if (!(event instanceof EntityDamageByEntityEvent by)) return;
        Player attacker = playerBehind(by.getDamager());
        if (attacker == null) return;
        Companion c = companionOf(event.getEntity());
        if (c == null) return;
        if (!authed(attacker)) return;
        if (attacker.getUniqueId().equals(c.owner)) c.hitByOwner(attacker);
        else c.hitByStranger(attacker);
    }

    /** Remembers which monster an owner is fighting, so their companion can join in. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOwnerAttack(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Enemy)) return;
        Player attacker = playerBehind(event.getDamager());
        if (attacker == null) return;
        Companion c = companions.get(attacker.getUniqueId());
        if (c == null) return;
        c.ownerTarget = event.getEntity().getUniqueId();
        c.ownerTargetTick = tick;
    }

    private static Player playerBehind(Entity damager) {
        if (damager instanceof Player p) return p;
        if (damager instanceof Projectile pr && pr.getShooter() instanceof Player p) return p;
        return null;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeath(EntityDeathEvent event) {
        if (!isCompanion(event.getEntity())) return;
        event.getDrops().clear();
        event.setDroppedExp(0);
    }

    @EventHandler(ignoreCancelled = true)
    public void onCombust(EntityCombustEvent event) {
        if (isCompanion(event.getEntity())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPortal(EntityPortalEvent event) {
        if (isCompanion(event.getEntity())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPortalReady(EntityPortalReadyEvent event) {
        if (isCompanion(event.getEntity())) event.setCancelled(true);
    }

    /** Companions are never saved with the world; anything that still turns up is a leftover. */
    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        for (Entity e : event.getEntities()) if (isCompanion(e)) companionOf(e);
    }

    @EventHandler
    public void onBagClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder(false) instanceof Companion.BagHolder h) h.companion.save();
    }
}
