package ru.nosmiworld.nosmipvp;

import net.md_5.bungee.api.ChatColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.projectiles.ProjectileSource;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class NosmiPvP extends JavaPlugin implements Listener, TabCompleter {

    private static final long PVP_DURATION_MS = 30_000L;
    private static final long CD_ENDER_PEARL = 60_000L;
    private static final long CD_CHORUS = 60_000L;
    private static final long CD_ENCHANTED_GAPPLE = 75_000L;
    private static final long CD_GAPPLE = 25_000L;
    private static final long CD_WIND_CHARGE = 15_000L;
    private static final long CD_MACE_HIT = 10_000L;
    private static final long CD_MACE_EQUIP = 5_000L;

    private static final String GUI_KITS = "§8» §6§lНаборы сервера NosmiWorld";
    private static final String GUI_PREVIEW_PREFIX = "§8» §eПросмотр кита: §f";
    private static final Pattern TIME_PATTERN = Pattern.compile("(\\d+)\\s*([а-яa-z]+)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private final Map<UUID, Long> pvpExpire = new ConcurrentHashMap<>();
    private final Map<UUID, BossBar> pvpBars = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, Long>> itemCooldowns = new ConcurrentHashMap<>();
    private final Set<UUID> punishOnQuit = ConcurrentHashMap.newKeySet();

    private NamespacedKey kitKey;
    private File kitsFile;
    private FileConfiguration kitsConfig;
    private boolean serverShuttingDown = false;
    private int rgbTick = 0;

    @Override
    public void onEnable() {
        kitKey = new NamespacedKey(this, "kit_id");
        loadKitsFile();

        Bukkit.getPluginManager().registerEvents(this, this);
        for (String cmd : Arrays.asList("kit", "kits", "pvp")) {
            if (getCommand(cmd) != null) {
                getCommand(cmd).setTabCompleter(this);
            }
        }

        new BukkitRunnable() {
            @Override
            public void run() {
                rgbTick = (rgbTick + 8) % 360;
                long now = System.currentTimeMillis();

                for (UUID uuid : new ArrayList<>(pvpExpire.keySet())) {
                    Player p = Bukkit.getPlayer(uuid);
                    if (p == null || !p.isOnline()) continue;

                    long end = pvpExpire.getOrDefault(uuid, 0L);
                    long left = end - now;

                    if (left <= 0) {
                        endPvP(p, true);
                        continue;
                    }

                    BossBar bar = pvpBars.computeIfAbsent(uuid, id -> {
                        BossBar b = Bukkit.createBossBar("", BarColor.RED, BarStyle.SOLID);
                        b.addPlayer(p);
                        return b;
                    });

                    double secLeft = Math.ceil(left / 100.0) / 10.0;
                    String title = makeRgbText("ПвП-Режим", rgbTick) + " §8• §fОсталось: §e" + String.format(Locale.US, "%.1f", secLeft) + " сек.";
                    bar.setTitle(title);
                    bar.setProgress(Math.max(0.0, Math.min(1.0, (double) left / PVP_DURATION_MS)));

                    if (rgbTick < 120) bar.setColor(BarColor.RED);
                    else if (rgbTick < 240) bar.setColor(BarColor.YELLOW);
                    else bar.setColor(BarColor.PURPLE);
                }
            }
        }.runTaskTimer(this, 0L, 2L);
    }

    @Override
    public void onDisable() {
        serverShuttingDown = true;
        for (BossBar bar : pvpBars.values()) {
            bar.removeAll();
        }
        pvpBars.clear();
        pvpExpire.clear();
        punishOnQuit.clear();
        saveKitsFile();
    }

    @EventHandler
    public void onServerCommand(ServerCommandEvent e) {
        String cmd = e.getCommand().toLowerCase().trim();
        if (cmd.startsWith("stop") || cmd.startsWith("restart") || cmd.startsWith("spigot:restart")) {
            serverShuttingDown = true;
        }
    }
    public boolean isInPvP(Player p) {
        return pvpExpire.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis();
    }

    public void enterPvP(Player p) {
        if (p == null || !p.isOnline() || p.hasPermission("nosmipvp.bypass")) return;
        boolean wasInPvP = isInPvP(p);
        pvpExpire.put(p.getUniqueId(), System.currentTimeMillis() + PVP_DURATION_MS);

        if (p.getAllowFlight()) {
            p.setFlying(false);
            p.setAllowFlight(false);
        }
        if (p.isInvulnerable()) {
            p.setInvulnerable(false);
        }

        if (!wasInPvP) {
            p.sendMessage(color("&#FF4B4B&l⚔ &cВы вошли в &lПвП-Режим &cна &e30 секунд&c! Не выходите с сервера!"));
            p.playSound(p.getLocation(), Sound.ENTITY_WITHER_SPAWN, 0.5f, 1.5f);
        }
    }

    public void endPvP(Player p, boolean notify) {
        UUID uuid = p.getUniqueId();
        pvpExpire.remove(uuid);
        BossBar bar = pvpBars.remove(uuid);
        if (bar != null) bar.removeAll();
        if (notify && p.isOnline()) {
            p.sendMessage(color("&#55FF55&l✔ &aВы вышли из &lПвП-Режима&a!"));
            p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1.2f);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerKick(PlayerKickEvent e) {
        if (!serverShuttingDown && isInPvP(e.getPlayer())) {
            punishOnQuit.add(e.getPlayer().getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        UUID uuid = p.getUniqueId();
        boolean shouldPunish = !serverShuttingDown && (isInPvP(p) || punishOnQuit.remove(uuid));

        endPvP(p, false);
        itemCooldowns.remove(uuid);

        if (shouldPunish) {
            for (ItemStack item : p.getInventory().getContents()) {
                if (item != null && item.getType() != Material.AIR) {
                    p.getWorld().dropItemNaturally(p.getLocation(), item.clone());
                }
            }
            p.getInventory().clear();
            p.getInventory().setArmorContents(new ItemStack[4]);
            p.getInventory().setItemInOffHand(null);
            p.setHealth(0.0);

            String msg = color("&#FF4B4B&l⚔ &fИгрок &e" + p.getName() + " &fвышел во время &cПвП-Режима &fи потерял все вещи!");
            for (Player online : Bukkit.getOnlinePlayers()) {
                online.sendMessage(msg);
            }
        }
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent e) {
        punishOnQuit.remove(e.getEntity().getUniqueId());
        endPvP(e.getEntity(), false);
        itemCooldowns.remove(e.getEntity().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCommandInPvP(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (!isInPvP(p) || p.hasPermission("nosmipvp.bypass")) return;
        String cmd = e.getMessage().toLowerCase().split(" ")[0];
        List<String> allowed = Arrays.asList("/msg", "/m", "/tell", "/w", "/r", "/reply", "/pvp", "/ct", "/combat");
        if (!allowed.contains(cmd)) {
            e.setCancelled(true);
            p.sendMessage(color("&#FF4B4B✖ &cЭта команда запрещена во время &lПвП-Режима&c!"));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCombatDamage(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;

        Player attacker = null;
        if (e.getDamager() instanceof Player p) {
            attacker = p;
        } else if (e.getDamager() instanceof Projectile proj) {
            ProjectileSource src = proj.getShooter();
            if (src instanceof Player p) attacker = p;
        }

        if (attacker == null || attacker.equals(victim)) return;

        // Проверка булавы
        if (attacker.getInventory().getItemInMainHand().getType() == Material.MACE) {
            if (!isInPvP(attacker)) {
                e.setCancelled(true);
                attacker.sendMessage(color("&#FF4B4B✖ &cБулавой можно бить только во время &lПвП-Режима&c!"));
                return;
            }
            long equipLeft = getCooldownLeft(attacker, "mace_equip");
            if (equipLeft > 0) {
                e.setCancelled(true);
                attacker.sendMessage(color("&#FF4B4B✖ &cПодождите ещё &e" + formatSec(equipLeft) + " сек. &cпосле взятия булавы в руку!"));
                return;
            }
            long hitLeft = getCooldownLeft(attacker, "mace_hit");
            if (hitLeft > 0) {
                e.setCancelled(true);
                attacker.sendMessage(color("&#FF4B4B✖ &cПерезарядка удара булавой: &e" + formatSec(hitLeft) + " сек."));
                return;
            }
            setCooldown(attacker, "mace_hit", CD_MACE_HIT);
        }

        enterPvP(attacker);
        enterPvP(victim);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPotionSplash(PotionSplashEvent e) {
        if (!(e.getPotion().getShooter() instanceof Player attacker)) return;
        for (LivingEntity ent : e.getAffectedEntities()) {
            if (ent instanceof Player victim && !victim.equals(attacker)) {
                enterPvP(attacker);
                enterPvP(victim);
            }
        }
    }

    @EventHandler
    public void onItemHeld(PlayerItemHeldEvent e) {
        Player p = e.getPlayer();
        ItemStack next = p.getInventory().getItem(e.getNewSlot());
        if (next != null && next.getType() == Material.MACE) {
            setCooldown(p, "mace_equip", CD_MACE_EQUIP);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onItemInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack item = e.getItem();
        if (item == null || item.getType() == Material.AIR) return;

        Player p = e.getPlayer();
        Material type = item.getType();

        // Интеграция с xTrap: распознаём предметы трапки/пласта по NBT/названию и выдаём PvP-режим
        if (isXTrapItem(item)) {
            enterPvP(p);
            for (Entity near : p.getNearbyEntities(6, 6, 6)) {
                if (near instanceof Player target && !target.equals(p)) {
                    enterPvP(target);
                }
            }
            return;
        }

        if (!isInPvP(p)) return;

        if (type == Material.ENDER_PEARL) {
            if (!checkAndApplyCooldown(p, "pearl", CD_ENDER_PEARL, "Эндер-пёрл")) e.setCancelled(true);
        } else if (type == Material.WIND_CHARGE) {
            if (!checkAndApplyCooldown(p, "wind", CD_WIND_CHARGE, "Заряд ветра")) e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemConsume(PlayerItemConsumeEvent e) {
        Player p = e.getPlayer();
        if (!isInPvP(p)) return;

        Material type = e.getItem().getType();
        if (type == Material.CHORUS_FRUIT) {
            if (!checkAndApplyCooldown(p, "chorus", CD_CHORUS, "Плод хоруса")) e.setCancelled(true);
        } else if (type == Material.ENCHANTED_GOLDEN_APPLE) {
            if (!checkAndApplyCooldown(p, "egapple", CD_ENCHANTED_GAPPLE, "Чарка")) e.setCancelled(true);
        } else if (type == Material.GOLDEN_APPLE) {
            if (!checkAndApplyCooldown(p, "gapple", CD_GAPPLE, "Золотое яблоко")) e.setCancelled(true);
        }
    }

    private boolean isXTrapItem(ItemStack item) {
        if (!item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        for (NamespacedKey key : meta.getPersistentDataContainer().getKeys()) {
            String full = key.toString().toLowerCase();
            if (full.contains("xtrap") || full.contains("trap") || full.contains("plast")) return true;
        }
        if (meta.hasDisplayName()) {
            String dn = ChatColor.stripColor(meta.getDisplayName()).toLowerCase();
            if (dn.contains("трапк") || dn.contains("пласт") || dn.contains("xtrap")) return true;
        }
        return false;
    }

    private boolean checkAndApplyCooldown(Player p, String key, long durationMs, String itemName) {
        long left = getCooldownLeft(p, key);
        if (left > 0) {
            p.sendMessage(color("&#FF4B4B✖ &cПредмет &e" + itemName + " &cна перезарядке ещё &e" + formatSec(left) + " сек."));
            p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.2f);
            return false;
        }
        setCooldown(p, key, durationMs);
        return true;
    }

    private void setCooldown(Player p, String key, long durationMs) {
        itemCooldowns.computeIfAbsent(p.getUniqueId(), id -> new ConcurrentHashMap<>())
                .put(key, System.currentTimeMillis() + durationMs);
    }

    private long getCooldownLeft(Player p, String key) {
        Map<String, Long> map = itemCooldowns.get(p.getUniqueId());
        if (map == null) return 0L;
        return Math.max(0L, map.getOrDefault(key, 0L) - System.currentTimeMillis());
    }

    private String formatSec(long ms) {
        return String.format(Locale.US, "%.1f", Math.ceil(ms / 100.0) / 10.0);
    }
        @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        String name = cmd.getName().toLowerCase();
        List<String> list = new ArrayList<>();

        if (name.equals("kit")) {
            if (args.length == 1) {
                if (sender.hasPermission("nosmipvp.admin")) {
                    list.addAll(Arrays.asList("create", "delete", "reload"));
                }
                ConfigurationSection kits = kitsConfig.getConfigurationSection("kits");
                if (kits != null) {
                    for (String k : kits.getKeys(false)) {
                        if (sender.hasPermission("nosmipvp.kit." + k) || sender.hasPermission("nosmipvp.admin")) {
                            list.add(k);
                        }
                    }
                }
            } else if (args.length == 2 && sender.hasPermission("nosmipvp.admin")) {
                if (args[0].equalsIgnoreCase("delete")) {
                    ConfigurationSection kits = kitsConfig.getConfigurationSection("kits");
                    if (kits != null) list.addAll(kits.getKeys(false));
                } else if (args[0].equalsIgnoreCase("create")) {
                    list.add("start");
                }
            } else if (args.length == 3 && args[0].equalsIgnoreCase("create") && sender.hasPermission("nosmipvp.admin")) {
                list.addAll(Arrays.asList("5 секунд", "10 минут", "12 часов", "1 день", "7 дней"));
            }
        } else if (name.equals("pvp")) {
            if (args.length == 1) {
                list.add("status");
                if (sender.hasPermission("nosmipvp.admin")) {
                    list.addAll(Arrays.asList("tag", "untag"));
                }
            } else if (args.length == 2 && sender.hasPermission("nosmipvp.admin")) {
                for (Player p : Bukkit.getOnlinePlayers()) list.add(p.getName());
            }
        }

        String cur = args[args.length - 1].toLowerCase();
        return list.stream().filter(s -> s.toLowerCase().startsWith(cur)).collect(Collectors.toList());
    }
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        String name = cmd.getName().toLowerCase();

        if (name.equals("pvp")) {
            if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
                if (!(sender instanceof Player p)) return true;
                if (isInPvP(p)) {
                    long left = pvpExpire.get(p.getUniqueId()) - System.currentTimeMillis();
                    p.sendMessage(color("&#FF4B4B⚔ &cВы в &lПвП-Режиме&c! Осталось: &e" + formatSec(left) + " сек."));
                } else {
                    p.sendMessage(color("&#55FF55✔ &aВы не находитесь в ПвП-Режиме."));
                }
                return true;
            }
            if (sender.hasPermission("nosmipvp.admin") && args.length >= 2) {
                Player target = Bukkit.getPlayer(args[1]);
                if (target == null) {
                    sender.sendMessage(color("&cИгрок не в сети!"));
                    return true;
                }
                if (args[0].equalsIgnoreCase("tag")) {
                    enterPvP(target);
                    sender.sendMessage(color("&aИгроку &e" + target.getName() + " &aвыдан ПвП-Режим."));
                } else if (args[0].equalsIgnoreCase("untag")) {
                    endPvP(target, true);
                    sender.sendMessage(color("&aС игрока &e" + target.getName() + " &aснят ПвП-Режим."));
                }
                return true;
            }
            return true;
        }

        if (!(sender instanceof Player p)) {
            sender.sendMessage("Только для игроков!");
            return true;
        }

        if (name.equals("kits")) {
            openKitsMenu(p);
            return true;
        }

        if (name.equals("kit")) {
            if (args.length == 0) {
                openKitsMenu(p);
                return true;
            }
            if (args[0].equalsIgnoreCase("reload") && p.hasPermission("nosmipvp.admin")) {
                loadKitsFile();
                p.sendMessage(color("&#55FF55✔ &aКонфиг китов перезагружен!"));
                return true;
            }
            if (args[0].equalsIgnoreCase("delete") && p.hasPermission("nosmipvp.admin")) {
                if (args.length < 2) {
                    p.sendMessage(color("&cИспользование: /kit delete <название>"));
                    return true;
                }
                String kitId = args[1].toLowerCase();
                if (!kitsConfig.isConfigurationSection("kits." + kitId)) {
                    p.sendMessage(color("&cКит &e" + kitId + " &cне найден!"));
                    return true;
                }
                kitsConfig.set("kits." + kitId, null);
                saveKitsFile();
                p.sendMessage(color("&#55FF55✔ &aКит &e" + kitId + " &aудалён."));
                return true;
            }
            if (args[0].equalsIgnoreCase("create") && p.hasPermission("nosmipvp.admin")) {
                if (args.length < 3) {
                    p.sendMessage(color("&cИспользование: /kit create <название> <кд> &7(пример: /kit create start 12 часов)"));
                    return true;
                }
                String kitId = args[1].toLowerCase().replaceAll("[^a-zа-я0-9_-]", "");
                if (kitId.isEmpty()) {
                    p.sendMessage(color("&cНекорректное название кита!"));
                    return true;
                }
                String timeStr = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
                long cooldownMs = parseDuration(timeStr);
                if (cooldownMs < 0) {
                    p.sendMessage(color("&cНеверный формат времени! Примеры: &e5 секунд&c, &e30 минут&c, &e12 часов&c, &e7 дней"));
                    return true;
                }
                ItemStack icon = p.getInventory().getItemInMainHand();
                if (icon.getType() == Material.AIR) icon = new ItemStack(Material.CHEST);

                kitsConfig.set("kits." + kitId + ".cooldown", cooldownMs);
                kitsConfig.set("kits." + kitId + ".icon", icon.getType().name());
                kitsConfig.set("kits." + kitId + ".contents", Arrays.asList(p.getInventory().getStorageContents()));
                kitsConfig.set("kits." + kitId + ".armor", Arrays.asList(p.getInventory().getArmorContents()));
                kitsConfig.set("kits." + kitId + ".offhand", p.getInventory().getItemInOffHand());
                saveKitsFile();

                p.sendMessage(color("&#55FF55✔ &aКит &e" + kitId + " &aуспешно создан!"));
                p.sendMessage(color(" &8• &7Кулдаун: &#FFD700" + formatDuration(cooldownMs)));
                p.sendMessage(color(" &8• &7Право для RealPermissions: &#8FD2FFnosmipvp.kit." + kitId));
                return true;
            }
            claimKit(p, args[0].toLowerCase());
            return true;
        }
        return false;
    }
    private void claimKit(Player p, String kitId) {
        if (!kitsConfig.isConfigurationSection("kits." + kitId)) {
            p.sendMessage(color("&#FF4B4B✖ &cКит &e" + kitId + " &cне существует!"));
            return;
        }
        String perm = "nosmipvp.kit." + kitId;
        if (!p.hasPermission(perm) && !p.hasPermission("nosmipvp.admin")) {
            p.sendMessage(color("&#FF4B4B✖ &cУ вас нет доступа к набору &e" + kitId + "&c! &7(Право: " + perm + ")"));
            p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 1f);
            return;
        }
        long cooldown = kitsConfig.getLong("kits." + kitId + ".cooldown", 0L);
        long lastUsed = kitsConfig.getLong("cooldowns." + p.getUniqueId() + "." + kitId, 0L);
        long now = System.currentTimeMillis();

        if (!p.hasPermission("nosmipvp.kit.bypass") && (lastUsed + cooldown) > now) {
            long left = (lastUsed + cooldown) - now;
            p.sendMessage(color("&#FF4B4B✖ &cНабор &e" + kitId + " &cбудет доступен через: &#FFD700" + formatDuration(left)));
            p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 1f);
            return;
        }
        List<?> rawContents = kitsConfig.getList("kits." + kitId + ".contents", Collections.emptyList());
        List<?> rawArmor = kitsConfig.getList("kits." + kitId + ".armor", Collections.emptyList());
        ItemStack offhand = kitsConfig.getItemStack("kits." + kitId + ".offhand");

        List<ItemStack> toGive = new ArrayList<>();
        for (Object obj : rawContents) {
            if (obj instanceof ItemStack item && item.getType() != Material.AIR) toGive.add(item.clone());
        }
        ItemStack[] armor = p.getInventory().getArmorContents();
        for (int i = 0; i < Math.min(4, rawArmor.size()); i++) {
            if (rawArmor.get(i) instanceof ItemStack arm && arm.getType() != Material.AIR) {
                if (armor[i] == null || armor[i].getType() == Material.AIR) armor[i] = arm.clone();
                else toGive.add(arm.clone());
            }
        }
        p.getInventory().setArmorContents(armor);

        if (offhand != null && offhand.getType() != Material.AIR) {
            if (p.getInventory().getItemInOffHand().getType() == Material.AIR) p.getInventory().setItemInOffHand(offhand.clone());
            else toGive.add(offhand.clone());
        }
        for (ItemStack item : toGive) {
            HashMap<Integer, ItemStack> leftOver = p.getInventory().addItem(item);
            for (ItemStack drop : leftOver.values()) p.getWorld().dropItemNaturally(p.getLocation(), drop);
        }
        kitsConfig.set("cooldowns." + p.getUniqueId() + "." + kitId, now);
        saveKitsFile();

        p.sendMessage(color("&#55FF55✔ &aВы успешно получили набор &#FFD700&l" + kitId.toUpperCase() + "&a!"));
        p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1.2f);
    }

      private void openKitsMenu(Player p) {
        Inventory inv = Bukkit.createInventory(null, 45, GUI_KITS);
        fillGlass(inv, Material.BLACK_STAINED_GLASS_PANE, Material.LIGHT_BLUE_STAINED_GLASS_PANE);

        ConfigurationSection kits = kitsConfig.getConfigurationSection("kits");
        int slot = 10;
        long now = System.currentTimeMillis();

        if (kits != null) {
            for (String kitId : kits.getKeys(false)) {
                if (slot == 17 || slot == 26) slot += 2;
                if (slot > 34) break;

                Material iconMat = Material.matchMaterial(kitsConfig.getString("kits." + kitId + ".icon", "CHEST"));
                if (iconMat == null) iconMat = Material.CHEST;

                long cooldown = kitsConfig.getLong("kits." + kitId + ".cooldown", 0L);
                long lastUsed = kitsConfig.getLong("cooldowns." + p.getUniqueId() + "." + kitId, 0L);
                boolean hasPerm = p.hasPermission("nosmipvp.kit." + kitId) || p.hasPermission("nosmipvp.admin");
                long left = (lastUsed + cooldown) - now;

                List<String> lore = new ArrayList<>();
                lore.add("&8&m────────────────────────");
                lore.add("&7Перезарядка: &#FFD700" + formatDuration(cooldown));
                if (!hasPerm) {
                    lore.add("&7Статус: &#FF4B4B✖ Нет прав");
                } else if (left > 0 && !p.hasPermission("nosmipvp.kit.bypass")) {
                    lore.add("&7Статус: &#FFAA00⏳ Доступен через " + formatDuration(left));
                } else {
                    lore.add("&7Статус: &#55FF55✔ Готов к получению!");
                }
                lore.add("&8&m────────────────────────");
                lore.add("&#55FF55▶ ЛКМ &7— забрать набор");
                lore.add("&#8FD2FF▶ ПКМ &7— посмотреть содержимое");

                inv.setItem(slot++, makeGuiItem(iconMat, "&#8FD2FF&lНабор " + kitId.toUpperCase(), lore, "menu:" + kitId));
            }
        }
        p.openInventory(inv);
    }
    private void openKitPreview(Player p, String kitId) {
        Inventory inv = Bukkit.createInventory(null, 54, GUI_PREVIEW_PREFIX + kitId.toUpperCase());
        fillBottomBar(inv);

        List<?> rawContents = kitsConfig.getList("kits." + kitId + ".contents", Collections.emptyList());
        for (int i = 0; i < Math.min(36, rawContents.size()); i++) {
            if (rawContents.get(i) instanceof ItemStack item && item.getType() != Material.AIR) {
                inv.setItem(i, item.clone());
            }
        }

        List<?> rawArmor = kitsConfig.getList("kits." + kitId + ".armor", Collections.emptyList());
        for (int i = 0; i < Math.min(4, rawArmor.size()); i++) {
            if (rawArmor.get(i) instanceof ItemStack arm && arm.getType() != Material.AIR) {
                inv.setItem(36 + i, arm.clone());
            }
        }

        ItemStack offhand = kitsConfig.getItemStack("kits." + kitId + ".offhand");
        if (offhand != null && offhand.getType() != Material.AIR) {
            inv.setItem(40, offhand.clone());
        }

        inv.setItem(48, makeGuiItem(Material.ARROW, "&#FFAA00« Назад ко всем китам", Collections.singletonList("&7Нажмите, чтобы вернуться"), "back"));
        inv.setItem(50, makeGuiItem(Material.LIME_DYE, "&#55FF55&l✔ Забрать этот набор", Collections.singletonList("&7Нажмите, чтобы получить предметы"), "claim:" + kitId));

        p.openInventory(inv);
    }

    @EventHandler
    public void onKitGuiClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        String title = e.getView().getTitle();
        if (!title.equals(GUI_KITS) && !title.startsWith(GUI_PREVIEW_PREFIX)) return;
        e.setCancelled(true);

        ItemStack clicked = e.getCurrentItem();
        if (clicked == null || !clicked.hasItemMeta()) return;

        String action = clicked.getItemMeta().getPersistentDataContainer().get(kitKey, PersistentDataType.STRING);
        if (action == null) return;

        if (action.equals("back")) {
            openKitsMenu(p);
        } else if (action.startsWith("claim:")) {
            p.closeInventory();
            claimKit(p, action.substring(6));
        } else if (action.startsWith("menu:")) {
            String kitId = action.substring(5);
            if (e.getClick() == ClickType.RIGHT || e.getClick() == ClickType.SHIFT_RIGHT) {
                openKitPreview(p, kitId);
            } else {
                p.closeInventory();
                claimKit(p, kitId);
            }
        }
    }
    private long parseDuration(String input) {
        Matcher m = TIME_PATTERN.matcher(input);
        long totalMs = 0L;
        boolean found = false;
        while (m.find()) {
            found = true;
            long val = Long.parseLong(m.group(1));
            String unit = m.group(2).toLowerCase();
            if (unit.startsWith("с") || unit.startsWith("s")) totalMs += val * 1000L;
            else if (unit.startsWith("м") || unit.startsWith("m")) totalMs += val * 60_000L;
            else if (unit.startsWith("ч") || unit.startsWith("h")) totalMs += val * 3_600_000L;
            else if (unit.startsWith("д") || unit.startsWith("d")) totalMs += val * 86_400_000L;
            else return -1L;
        }
        return found ? totalMs : -1L;
    }

    private String formatDuration(long ms) {
        if (ms <= 0) return "0 сек.";
        long sec = ms / 1000L;
        long days = sec / 86400; sec %= 86400;
        long hours = sec / 3600; sec %= 3600;
        long mins = sec / 60; sec %= 60;

        StringBuilder sb = new StringBuilder();
        if (days > 0) sb.append(days).append(" дн. ");
        if (hours > 0) sb.append(hours).append(" ч. ");
        if (mins > 0) sb.append(mins).append(" мин. ");
        if (sec > 0 || sb.isEmpty()) sb.append(sec).append(" сек.");
        return sb.toString().trim();
    }

    private void fillGlass(Inventory inv, Material filler, Material border) {
        ItemStack f = makeGuiItem(filler, " ", Collections.emptyList(), null);
        ItemStack b = makeGuiItem(border, " ", Collections.emptyList(), null);
        int size = inv.getSize();
        for (int i = 0; i < size; i++) {
            if (i < 9 || i >= size - 9 || i % 9 == 0 || i % 9 == 8) inv.setItem(i, b);
            else inv.setItem(i, f);
        }
    }

    private void fillBottomBar(Inventory inv) {
        ItemStack b = makeGuiItem(Material.GRAY_STAINED_GLASS_PANE, " ", Collections.emptyList(), null);
        for (int i = 45; i < 54; i++) inv.setItem(i, b);
    }

    private ItemStack makeGuiItem(Material mat, String name, List<String> lore, String tag) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(color(name));
            List<String> colored = new ArrayList<>();
            for (String s : lore) colored.add(color(s));
            meta.setLore(colored);
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
            if (tag != null) {
                meta.getPersistentDataContainer().set(kitKey, PersistentDataType.STRING, tag);
            }
            item.setItemMeta(meta);
        }
        return item;
    }

    private String makeRgbText(String text, int startHue) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            float hue = ((startHue + i * 18) % 360) / 360f;
            java.awt.Color awt = java.awt.Color.getHSBColor(hue, 0.85f, 1.0f);
            sb.append(ChatColor.of(awt)).append("§l").append(text.charAt(i));
        }
        return sb.toString();
    }

    private String color(String text) {
        if (text == null || text.isEmpty()) return "";
        Matcher m = Pattern.compile("&#([A-Fa-f0-9]{6})").matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, ChatColor.of("#" + m.group(1)).toString());
        }
        m.appendTail(sb);
        return ChatColor.translateAlternateColorCodes('&', sb.toString());
    }

    private void loadKitsFile() {
        kitsFile = new File(getDataFolder(), "kits.yml");
        if (!kitsFile.exists()) {
            try {
                getDataFolder().mkdirs();
                kitsFile.createNewFile();
            } catch (IOException ignored) {}
        }
        kitsConfig = YamlConfiguration.loadConfiguration(kitsFile);
    }

    private void saveKitsFile() {
        try {
            kitsConfig.save(kitsFile);
        } catch (IOException ignored) {}
    }
}
