package com.survivalmine;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCreativeEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class SurvivalMine extends JavaPlugin implements Listener {

    enum Rank {
        PLAYER("player", "§7Игрок"),
        SHAKHTER("shakhter", "§6Шахтёр"),
        PHOENIX("phoenix", "§cФеникс"),
        ADMIN("admin", "§4Админ"),
        OWNER("owner", "§4§lВладелец");

        final String key;
        final String prefix;

        Rank(String key, String prefix) {
            this.key = key;
            this.prefix = prefix;
        }

        static Rank of(String s) {
            if (s == null) return null;
            for (Rank r : values()) {
                if (r.key.equalsIgnoreCase(s) || r.name().equalsIgnoreCase(s)) return r;
            }
            return null;
        }
    }

    static class Holder implements InventoryHolder {
        final String type;
        int page;
        List<Long> ids = new ArrayList<>();
        Inventory inv;

        Holder(String type) {
            this.type = type;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    static class Listing {
        long id;
        UUID seller;
        String sellerName;
        long price;
        ItemStack item;
    }

    static final String MENU_NAME = "§aМеню сервера";
    static final List<String> KITS = List.of("start", "waxter", "phoenix");
    static final Set<String> ADMIN_BLOCKED = Set.of("ban", "ban-ip", "banip", "pardon", "pardon-ip", "unban",
            "banlist", "op", "deop", "stop", "rangvubor", "rank");

    private File dataFile;
    private File ahFile;
    private YamlConfiguration data;
    private final List<Listing> listings = new ArrayList<>();
    private long nextId = 1;
    private final Map<UUID, Scoreboard> boards = new HashMap<>();
    private final Map<UUID, Long> rtpCd = new HashMap<>();
    private final Map<UUID, Rank> rankCache = new ConcurrentHashMap<>();
    private final Random rnd = new Random();

    // ------------------------------------------------------------ lifecycle

    @Override
    public void onEnable() {
        getConfig().addDefault("server-name", "SurvivalMine");
        getConfig().addDefault("ip", "SurvivalMine.aternos.me");
        getConfig().addDefault("site", "SurvivalMineDonate.trademc.org");
        getConfig().addDefault("mob-reward", 5);
        getConfig().addDefault("phoenix-hourly", 1000);
        getConfig().addDefault("ah-max-listings", 10);
        getConfig().addDefault("rtp-radius", 5000);
        getConfig().addDefault("rtp-cooldown", 30);
        getConfig().addDefault("kit-hours.start", 24);
        getConfig().addDefault("kit-hours.waxter", 12);
        getConfig().addDefault("kit-hours.phoenix", 12);
        getConfig().options().copyDefaults(true);
        saveConfig();

        getDataFolder().mkdirs();
        dataFile = new File(getDataFolder(), "data.yml");
        ahFile = new File(getDataFolder(), "ah.yml");
        data = YamlConfiguration.loadConfiguration(dataFile);
        loadAh();

        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 20L, 20L);
        getServer().getScheduler().runTaskTimer(this, this::hourly, 72000L, 72000L);
        getServer().getScheduler().runTaskTimer(this, this::saveAll, 6000L, 6000L);
        for (Player p : Bukkit.getOnlinePlayers()) setupPlayer(p);
    }

    @Override
    public void onDisable() {
        saveAll();
    }

    private void saveAll() {
        try {
            data.save(dataFile);
        } catch (IOException ex) {
            getLogger().warning("Не удалось сохранить data.yml: " + ex.getMessage());
        }
        saveAh();
    }

    // ------------------------------------------------------------ data helpers

    private String key(UUID u, String k) {
        return "p." + u + "." + k;
    }

    Rank rank(UUID u) {
        Rank r = rankCache.get(u);
        if (r == null) {
            r = Rank.of(data.getString(key(u, "rank"), "player"));
            if (r == null) r = Rank.PLAYER;
            rankCache.put(u, r);
        }
        return r;
    }

    private long money(UUID u) {
        return data.getLong(key(u, "money"), 0L);
    }

    private void setMoney(UUID u, long v) {
        data.set(key(u, "money"), v);
    }

    private void addMoney(UUID u, long v) {
        setMoney(u, money(u) + v);
    }

    private long stat(UUID u, String k) {
        return data.getLong(key(u, k), 0L);
    }

    private void addStat(UUID u, String k, long v) {
        data.set(key(u, k), stat(u, k) + v);
    }

    private String fmt(long v) {
        return String.format(Locale.US, "%,d", v);
    }

    private Location spawn() {
        return data.getLocation("spawn");
    }

    private void giveItems(Player p, ItemStack... items) {
        for (ItemStack it : items) {
            Map<Integer, ItemStack> left = p.getInventory().addItem(it);
            for (ItemStack l : left.values()) p.getWorld().dropItemNaturally(p.getLocation(), l);
        }
    }

    private boolean isStaff(CommandSender s) {
        return s.isOp();
    }

    // ------------------------------------------------------------ player setup / scoreboard / tab

    private void setupPlayer(Player p) {
        UUID id = p.getUniqueId();
        data.set(key(id, "name"), p.getName());
        Scoreboard sb = Bukkit.getScoreboardManager().getNewScoreboard();
        Objective o = sb.registerNewObjective("sm", "dummy", "§a§l" + getConfig().getString("server-name"));
        o.setDisplaySlot(DisplaySlot.SIDEBAR);
        for (int i = 0; i < 13; i++) {
            org.bukkit.scoreboard.Team t = sb.registerNewTeam("l" + i);
            String entry = "§" + Integer.toHexString(i);
            t.addEntry(entry);
            o.getScore(entry).setScore(13 - i);
        }
        p.setScoreboard(sb);
        boards.put(id, sb);
        updateBoard(p);
        updateTab(p);
    }

    private void updateBoard(Player p) {
        UUID id = p.getUniqueId();
        Scoreboard sb = boards.get(id);
        if (sb == null) return;
        long s = stat(id, "played");
        String played = String.format(Locale.US, "%dh %dm %ds", s / 3600, (s / 60) % 60, s % 60);
        String[] lines = {
                "§7Ваш ник и статус:",
                rank(id).prefix + " §f" + p.getName(),
                "§fДоллары: §a$" + fmt(money(id)),
                "§fМайны: §e" + fmt(stat(id, "mines")),
                "",
                "§c§l--- СТАТИСТИКА ---",
                "§fСмертей: §c" + stat(id, "deaths"),
                "§fУбито игроков: §c" + stat(id, "kills"),
                "§fНаиграно: §a" + played,
                " ",
                "§fНаш сайт:",
                "§b" + getConfig().getString("server-name"),
                "§e" + getConfig().getString("site")
        };
        for (int i = 0; i < lines.length; i++) {
            org.bukkit.scoreboard.Team t = sb.getTeam("l" + i);
            if (t != null) t.setPrefix(lines[i]);
        }
    }

    private void updateTab(Player p) {
        double tps = Math.min(20.0, Bukkit.getTPS()[0]);
        Rank r = rank(p.getUniqueId());
        String header = "§a§l" + getConfig().getString("server-name") + "\n\n"
                + r.prefix + " §f" + p.getName() + "\n"
                + "§fПинг: §b" + p.getPing() + "\n"
                + "§fTPS: §e" + String.format(Locale.US, "%.2f", tps) + "\n"
                + "§aIP: " + getConfig().getString("ip");
        String footer = "\n§e" + getConfig().getString("site") + "\n§7" + Bukkit.getOnlinePlayers().size()
                + "/" + Bukkit.getMaxPlayers() + " §fОнлайн\n";
        p.setPlayerListHeaderFooter(header, footer);
        p.setPlayerListName(r.prefix + " §f" + p.getName());
    }

    private void tick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            addStat(p.getUniqueId(), "played", 1);
            updateBoard(p);
            updateTab(p);
        }
    }

    private void hourly() {
        long amount = getConfig().getLong("phoenix-hourly", 1000);
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (rank(p.getUniqueId()) == Rank.PHOENIX) {
                addMoney(p.getUniqueId(), amount);
                p.sendMessage("§aВы получили §f$" + fmt(amount) + " §aза час игры (Феникс).");
            }
        }
    }

    // ------------------------------------------------------------ GUI

    private ItemStack named(Material m, String name, String... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.setDisplayName(name);
        if (lore.length > 0) meta.setLore(List.of(lore));
        it.setItemMeta(meta);
        return it;
    }

    private void openMenu(Player p) {
        Holder h = new Holder("menu");
        Inventory inv = Bukkit.createInventory(h, 27, "§8Меню — выбор режима");
        h.inv = inv;
        ItemStack glass = named(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int i = 0; i < 27; i++) inv.setItem(i, glass);
        inv.setItem(11, named(Material.GRASS_BLOCK, "§aВыживание", "§7Нажми, чтобы попасть на спавн"));
        inv.setItem(15, named(Material.IRON_SWORD, "§cPvP", "§7Скоро..."));
        p.openInventory(inv);
    }

    private void openAh(Player p, int page) {
        Holder h = new Holder("ah");
        int maxPage = Math.max(0, (listings.size() - 1) / 45);
        if (page > maxPage) page = maxPage;
        if (page < 0) page = 0;
        h.page = page;
        Inventory inv = Bukkit.createInventory(h, 54, "§8Аукцион §7(стр. " + (page + 1) + ")");
        h.inv = inv;
        int start = page * 45;
        for (int i = 0; i < 45 && start + i < listings.size(); i++) {
            Listing l = listings.get(start + i);
            ItemStack it = l.item.clone();
            ItemMeta m = it.getItemMeta();
            List<String> lore = m.hasLore() ? new ArrayList<>(m.getLore()) : new ArrayList<>();
            lore.add("");
            lore.add("§aЦена: §f$" + fmt(l.price));
            lore.add("§7Продавец: §f" + l.sellerName);
            lore.add(l.seller.equals(p.getUniqueId()) ? "§cShift+ЛКМ — снять с продажи" : "§eЛКМ — купить");
            m.setLore(lore);
            it.setItemMeta(m);
            inv.setItem(i, it);
            h.ids.add(l.id);
        }
        ItemStack glass = named(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int i = 45; i < 54; i++) inv.setItem(i, glass);
        if (page > 0) inv.setItem(45, named(Material.ARROW, "§eНазад"));
        if (page < maxPage) inv.setItem(53, named(Material.ARROW, "§eВперёд"));
        inv.setItem(49, named(Material.EMERALD, "§aВаш баланс: §f$" + fmt(money(p.getUniqueId())),
                "§7Продать: /ah sell <цена>"));
        p.openInventory(inv);
    }

    private Listing findListing(long id) {
        for (Listing l : listings) if (l.id == id) return l;
        return null;
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof Holder h)) return;
        e.setCancelled(true);
        if (e.getClickedInventory() != top) return;
        if (!(e.getWhoClicked() instanceof Player p)) return;
        int slot = e.getRawSlot();

        if (h.type.equals("menu")) {
            if (slot == 11) {
                p.closeInventory();
                Location sp = spawn();
                if (sp != null) {
                    p.teleport(sp);
                    p.sendMessage("§aВы выбрали режим §fВыживание§a.");
                } else {
                    p.sendMessage("§cСпавн ещё не установлен (/setspawn).");
                }
            } else if (slot == 15) {
                p.sendMessage("§cPvP режим скоро появится!");
            }
            return;
        }

        if (h.type.equals("ah")) {
            if (slot == 45 && h.page > 0) {
                openAh(p, h.page - 1);
                return;
            }
            if (slot == 53 && e.getCurrentItem() != null && e.getCurrentItem().getType() == Material.ARROW) {
                openAh(p, h.page + 1);
                return;
            }
            if (slot < 0 || slot >= 45 || slot >= h.ids.size()) return;
            Listing l = findListing(h.ids.get(slot));
            if (l == null) {
                p.sendMessage("§cЭтот лот уже продан или снят.");
                openAh(p, h.page);
                return;
            }
            UUID me = p.getUniqueId();
            if (l.seller.equals(me)) {
                if (e.isShiftClick()) {
                    listings.remove(l);
                    giveItems(p, l.item);
                    p.sendMessage("§aЛот снят с продажи.");
                    saveAh();
                    openAh(p, h.page);
                }
                return;
            }
            if (money(me) < l.price) {
                p.sendMessage("§cНе хватает денег. Нужно $" + fmt(l.price));
                return;
            }
            addMoney(me, -l.price);
            addMoney(l.seller, l.price);
            listings.remove(l);
            giveItems(p, l.item);
            p.sendMessage("§aВы купили предмет за §f$" + fmt(l.price));
            Player seller = Bukkit.getPlayer(l.seller);
            if (seller != null) seller.sendMessage("§a" + p.getName() + " купил ваш лот за §f$" + fmt(l.price));
            saveAh();
            openAh(p, h.page);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Holder) e.setCancelled(true);
    }

    // ------------------------------------------------------------ auction storage

    private void loadAh() {
        YamlConfiguration ah = YamlConfiguration.loadConfiguration(ahFile);
        nextId = ah.getLong("next", 1);
        ConfigurationSection s = ah.getConfigurationSection("l");
        if (s == null) return;
        for (String k : s.getKeys(false)) {
            ItemStack item = s.getItemStack(k + ".item");
            if (item == null) continue;
            Listing l = new Listing();
            l.id = Long.parseLong(k);
            l.seller = UUID.fromString(s.getString(k + ".seller"));
            l.sellerName = s.getString(k + ".name", "?");
            l.price = s.getLong(k + ".price");
            l.item = item;
            listings.add(l);
        }
    }

    private void saveAh() {
        YamlConfiguration ah = new YamlConfiguration();
        ah.set("next", nextId);
        for (Listing l : listings) {
            String b = "l." + l.id;
            ah.set(b + ".seller", l.seller.toString());
            ah.set(b + ".name", l.sellerName);
            ah.set(b + ".price", l.price);
            ah.set(b + ".item", l.item);
        }
        try {
            ah.save(ahFile);
        } catch (IOException ex) {
            getLogger().warning("Не удалось сохранить ah.yml: " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------ events

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        setupPlayer(p);
        Rank r = rank(p.getUniqueId());
        if (r.ordinal() < Rank.PHOENIX.ordinal() && p.getAllowFlight()
                && (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE)) {
            p.setFlying(false);
            p.setAllowFlight(false);
        }
        if (!p.hasPlayedBefore()) {
            Bukkit.getScheduler().runTaskLater(this, () -> {
                giveItems(p, named(Material.COMPASS, MENU_NAME, "§7ПКМ — открыть меню"));
                Location sp = spawn();
                if (sp != null) p.teleport(sp);
                p.sendMessage("§aДобро пожаловать на §f" + getConfig().getString("server-name") + "§a! Меню: /menu");
            }, 2L);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        boards.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        Location sp = spawn();
        if (sp != null && !e.isBedSpawn() && !e.isAnchorSpawn()) e.setRespawnLocation(sp);
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack it = e.getItem();
        if (it == null || it.getType() != Material.COMPASS || !it.hasItemMeta()) return;
        ItemMeta m = it.getItemMeta();
        if (m.hasDisplayName() && MENU_NAME.equals(m.getDisplayName())) {
            e.setCancelled(true);
            openMenu(e.getPlayer());
        }
    }

    @EventHandler
    public void onChat(AsyncPlayerChatEvent e) {
        Rank r = rank(e.getPlayer().getUniqueId());
        e.setFormat(r.prefix + " §f%1$s§7: §f%2$s");
    }

    @EventHandler
    public void onMobKill(EntityDeathEvent e) {
        LivingEntity ent = e.getEntity();
        if (ent instanceof Player || ent instanceof ArmorStand) return;
        Player killer = ent.getKiller();
        if (killer == null) return;
        long reward = getConfig().getLong("mob-reward", 5);
        addMoney(killer.getUniqueId(), reward);
        killer.sendActionBar(Component.text("+$" + reward, NamedTextColor.GREEN));
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        addStat(e.getEntity().getUniqueId(), "deaths", 1);
        Player k = e.getEntity().getKiller();
        if (k != null) addStat(k.getUniqueId(), "kills", 1);
    }

    @EventHandler
    public void onBreak(BlockBreakEvent e) {
        addStat(e.getPlayer().getUniqueId(), "mines", 1);
    }

    // admin restrictions

    @EventHandler
    public void onCreative(InventoryCreativeEvent e) {
        if (e.getWhoClicked() instanceof Player p && rank(p.getUniqueId()) == Rank.ADMIN) {
            e.setCancelled(true);
            p.sendMessage("§cАдминам нельзя брать предметы из креатива.");
        }
    }

    @EventHandler
    public void onDropCreative(PlayerDropItemEvent e) {
        Player p = e.getPlayer();
        if (rank(p.getUniqueId()) == Rank.ADMIN && p.getGameMode() == GameMode.CREATIVE) {
            e.setCancelled(true);
            p.sendMessage("§cАдминам нельзя выкидывать предметы в креативе.");
        }
    }

    @EventHandler
    public void onAdminCmd(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (rank(p.getUniqueId()) != Rank.ADMIN) return;
        String c = e.getMessage().substring(1).split(" ")[0].toLowerCase();
        int i = c.indexOf(':');
        if (i >= 0) c = c.substring(i + 1);
        if (ADMIN_BLOCKED.contains(c)) {
            e.setCancelled(true);
            p.sendMessage("§cАдминам эта команда недоступна.");
        }
    }

    // ------------------------------------------------------------ commands

    private ItemStack[] kitItems(String k) {
        switch (k) {
            case "start":
                return new ItemStack[]{new ItemStack(Material.STONE_SWORD), new ItemStack(Material.STONE_PICKAXE),
                        new ItemStack(Material.STONE_AXE), new ItemStack(Material.STONE_SHOVEL),
                        new ItemStack(Material.BREAD, 16), new ItemStack(Material.TORCH, 16)};
            case "waxter":
                return new ItemStack[]{new ItemStack(Material.IRON_SWORD), new ItemStack(Material.IRON_PICKAXE),
                        new ItemStack(Material.IRON_AXE), new ItemStack(Material.IRON_SHOVEL),
                        new ItemStack(Material.COOKED_BEEF, 32), new ItemStack(Material.TORCH, 32)};
            default:
                return new ItemStack[]{new ItemStack(Material.DIAMOND_SWORD), new ItemStack(Material.DIAMOND_PICKAXE),
                        new ItemStack(Material.DIAMOND_AXE), new ItemStack(Material.DIAMOND_SHOVEL),
                        new ItemStack(Material.GOLDEN_APPLE, 8), new ItemStack(Material.COOKED_BEEF, 64)};
        }
    }

    private Rank kitRank(String k) {
        return k.equals("waxter") ? Rank.SHAKHTER : k.equals("phoenix") ? Rank.PHOENIX : Rank.PLAYER;
    }

    private void doRtp(Player p) {
        long now = System.currentTimeMillis();
        Long last = rtpCd.get(p.getUniqueId());
        long cd = getConfig().getLong("rtp-cooldown", 30) * 1000L;
        if (last != null && now - last < cd && rank(p.getUniqueId()).ordinal() < Rank.ADMIN.ordinal()) {
            p.sendMessage("§cПодожди ещё " + ((cd - (now - last)) / 1000 + 1) + " сек.");
            return;
        }
        World w = p.getWorld().getEnvironment() == World.Environment.NORMAL ? p.getWorld() : Bukkit.getWorlds().get(0);
        int r = getConfig().getInt("rtp-radius", 5000);
        for (int t = 0; t < 20; t++) {
            int x = rnd.nextInt(2 * r + 1) - r;
            int z = rnd.nextInt(2 * r + 1) - r;
            Block b = w.getHighestBlockAt(x, z);
            if (b.isLiquid() || !b.getType().isSolid() || b.getType().name().endsWith("_LEAVES")) continue;
            Location loc = b.getLocation().add(0.5, 1.0, 0.5);
            if (!w.getWorldBorder().isInside(loc)) continue;
            rtpCd.put(p.getUniqueId(), now);
            p.teleport(loc);
            p.sendMessage("§aТелепорт: §f" + loc.getBlockX() + " " + loc.getBlockY() + " " + loc.getBlockZ());
            return;
        }
        p.sendMessage("§cНе нашёл безопасное место, попробуй ещё раз.");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        String c = cmd.getName().toLowerCase();

        if (c.equals("deneg")) {
            if (!sender.isOp()) {
                sender.sendMessage("§cТолько для op.");
                return true;
            }
            if (args.length < 2) {
                sender.sendMessage("§e/deneg <ник> <сумма>");
                return true;
            }
            OfflinePlayer t = Bukkit.getPlayerExact(args[0]);
            if (t == null) t = Bukkit.getOfflinePlayerIfCached(args[0]);
            if (t == null) {
                sender.sendMessage("§cИгрок не найден.");
                return true;
            }
            long amount;
            try {
                amount = Long.parseLong(args[1]);
            } catch (NumberFormatException ex) {
                sender.sendMessage("§cСумма должна быть числом.");
                return true;
            }
            addMoney(t.getUniqueId(), amount);
            sender.sendMessage("§aВыдано §f$" + fmt(amount) + " §aигроку §f" + args[0]);
            if (t.getPlayer() != null) t.getPlayer().sendMessage("§aВам выдали §f$" + fmt(amount));
            return true;
        }

        if (c.equals("rangvubor")) {
            boolean ok = sender instanceof ConsoleCommandSender
                    || (sender instanceof Player sp && (rank(sp.getUniqueId()) == Rank.OWNER
                    || (sp.isOp() && rank(sp.getUniqueId()) != Rank.ADMIN)));
            if (!ok) {
                sender.sendMessage("§cРанги выдаёт только консоль, Владелец или главный op.");
                return true;
            }
            if (args.length < 2) {
                sender.sendMessage("§e/rangvubor <ник> <player|shakhter|phoenix|admin|owner>");
                return true;
            }
            Rank r = Rank.of(args[1]);
            OfflinePlayer t = Bukkit.getPlayerExact(args[0]);
            if (t == null) t = Bukkit.getOfflinePlayerIfCached(args[0]);
            if (r == null || t == null) {
                sender.sendMessage("§cНеверный ранг или игрок не найден.");
                return true;
            }
            UUID id = t.getUniqueId();
            data.set(key(id, "rank"), r.key);
            rankCache.put(id, r);
            t.setOp(r.ordinal() >= Rank.ADMIN.ordinal());
            sender.sendMessage("§aРанг игрока §f" + args[0] + " §a— " + r.prefix);
            Player on = t.getPlayer();
            if (on != null) {
                on.sendMessage("§aВаш ранг теперь: " + r.prefix);
                if (r.ordinal() < Rank.PHOENIX.ordinal() && on.getGameMode() != GameMode.CREATIVE
                        && on.getGameMode() != GameMode.SPECTATOR) {
                    on.setFlying(false);
                    on.setAllowFlight(false);
                }
            }
            return true;
        }

        if (c.equals("bal")) {
            OfflinePlayer t = null;
            if (args.length > 0) {
                t = Bukkit.getPlayerExact(args[0]);
                if (t == null) t = Bukkit.getOfflinePlayerIfCached(args[0]);
                if (t == null) {
                    sender.sendMessage("§cИгрок не найден.");
                    return true;
                }
            } else if (sender instanceof Player p) {
                t = p;
            }
            if (t == null) return true;
            sender.sendMessage("§aБаланс §f" + t.getName() + "§a: §f$" + fmt(money(t.getUniqueId())));
            return true;
        }

        if (!(sender instanceof Player p)) {
            sender.sendMessage("Эта команда только для игроков.");
            return true;
        }
        UUID id = p.getUniqueId();
        Rank myRank = rank(id);

        switch (c) {
            case "menu":
                openMenu(p);
                return true;

            case "setspawn":
                if (!isStaff(p)) {
                    p.sendMessage("§cТолько для админов.");
                    return true;
                }
                data.set("spawn", p.getLocation());
                p.sendMessage("§aСпавн установлен.");
                return true;

            case "spawn": {
                Location sp = spawn();
                if (sp == null) {
                    p.sendMessage("§cСпавн ещё не установлен.");
                } else {
                    p.teleport(sp);
                    p.sendMessage("§aТелепорт на спавн.");
                }
                return true;
            }

            case "rtp":
                doRtp(p);
                return true;

            case "pay": {
                if (args.length < 2) {
                    p.sendMessage("§e/pay <ник> <сумма>");
                    return true;
                }
                Player t = Bukkit.getPlayerExact(args[0]);
                if (t == null || t.equals(p)) {
                    p.sendMessage("§cИгрок не найден в сети.");
                    return true;
                }
                long amount;
                try {
                    amount = Long.parseLong(args[1]);
                } catch (NumberFormatException ex) {
                    p.sendMessage("§cСумма должна быть числом.");
                    return true;
                }
                if (amount <= 0 || money(id) < amount) {
                    p.sendMessage("§cНеверная сумма или не хватает денег.");
                    return true;
                }
                addMoney(id, -amount);
                addMoney(t.getUniqueId(), amount);
                p.sendMessage("§aВы отправили §f$" + fmt(amount) + " §a— " + t.getName());
                t.sendMessage("§a" + p.getName() + " отправил вам §f$" + fmt(amount));
                return true;
            }

            case "ah": {
                if (args.length == 0) {
                    openAh(p, 0);
                    return true;
                }
                if (args[0].equalsIgnoreCase("sell") || args[0].equalsIgnoreCase("продать")) {
                    if (args.length < 2) {
                        p.sendMessage("§e/ah sell <цена> §7(предмет в руке)");
                        return true;
                    }
                    long price;
                    try {
                        price = Long.parseLong(args[1]);
                    } catch (NumberFormatException ex) {
                        p.sendMessage("§cЦена должна быть числом.");
                        return true;
                    }
                    if (price <= 0 || price > 1_000_000_000L) {
                        p.sendMessage("§cЦена от 1 до 1 000 000 000.");
                        return true;
                    }
                    ItemStack hand = p.getInventory().getItemInMainHand();
                    if (hand.getType().isAir()) {
                        p.sendMessage("§cВозьми предмет в руку.");
                        return true;
                    }
                    int mine = 0;
                    for (Listing l : listings) if (l.seller.equals(id)) mine++;
                    if (mine >= getConfig().getInt("ah-max-listings", 10)) {
                        p.sendMessage("§cЛимит лотов достигнут.");
                        return true;
                    }
                    Listing l = new Listing();
                    l.id = nextId++;
                    l.seller = id;
                    l.sellerName = p.getName();
                    l.price = price;
                    l.item = hand.clone();
                    listings.add(l);
                    p.getInventory().setItemInMainHand(null);
                    p.sendMessage("§aПредмет выставлен за §f$" + fmt(price));
                    saveAh();
                    return true;
                }
                openAh(p, 0);
                return true;
            }

            case "kit": {
                if (args.length == 0) {
                    StringBuilder sb = new StringBuilder("§aДоступные киты: ");
                    for (String k : KITS) {
                        if (myRank.ordinal() >= kitRank(k).ordinal()) sb.append("§f").append(k).append(" ");
                    }
                    p.sendMessage(sb.toString());
                    return true;
                }
                String k = args[0].toLowerCase();
                if (!KITS.contains(k)) {
                    p.sendMessage("§cТакого кита нет.");
                    return true;
                }
                if (myRank.ordinal() < kitRank(k).ordinal()) {
                    p.sendMessage("§cЭтот кит недоступен для вашего ранга.");
                    return true;
                }
                long now = System.currentTimeMillis();
                long last = data.getLong(key(id, "kit." + k), 0L);
                long cd = getConfig().getLong("kit-hours." + k, 12) * 3600_000L;
                if (now - last < cd && myRank.ordinal() < Rank.ADMIN.ordinal()) {
                    long mins = (cd - (now - last)) / 60000 + 1;
                    p.sendMessage("§cКит будет доступен через " + mins + " мин.");
                    return true;
                }
                data.set(key(id, "kit." + k), now);
                giveItems(p, kitItems(k));
                p.sendMessage("§aВы получили кит §f" + k);
                return true;
            }

            case "fly": {
                if (myRank.ordinal() < Rank.PHOENIX.ordinal()) {
                    p.sendMessage("§c/fly доступен с ранга Феникс.");
                    return true;
                }
                boolean on = !p.getAllowFlight();
                p.setAllowFlight(on);
                if (!on) p.setFlying(false);
                p.sendMessage(on ? "§aПолёт включён." : "§cПолёт выключен.");
                return true;
            }

            case "smhelp": {
                p.sendMessage("§a--- Команды SurvivalMine ---");
                p.sendMessage("§f/menu §7— меню, §f/spawn§7, §f/rtp§7, §f/ah §7и §f/ah sell <цена>");
                p.sendMessage("§f/bal [ник]§7, §f/pay <ник> <сумма>§7, §f/kit [имя]");
                if (myRank.ordinal() >= Rank.PHOENIX.ordinal()) p.sendMessage("§f/fly");
                if (p.isOp()) p.sendMessage("§f/setspawn§7, §f/deneg <ник> <сумма>");
                if (p.isOp() && myRank != Rank.ADMIN) p.sendMessage("§f/rangvubor <ник> <ранг>");
                return true;
            }
            default:
                return false;
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        String c = cmd.getName().toLowerCase();
        String cur = args.length > 0 ? args[args.length - 1].toLowerCase() : "";
        if (args.length == 1 && (c.equals("deneg") || c.equals("pay") || c.equals("bal") || c.equals("rangvubor"))) {
            for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
        } else if (args.length == 2 && c.equals("rangvubor")) {
            for (Rank r : Rank.values()) out.add(r.key);
        } else if (args.length == 1 && c.equals("kit")) {
            out.addAll(KITS);
        } else if (args.length == 1 && c.equals("ah")) {
            out.add("sell");
        }
        out.removeIf(s -> !s.toLowerCase().startsWith(cur));
        return out;
    }
}
