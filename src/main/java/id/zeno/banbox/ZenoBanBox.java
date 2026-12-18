package id.zeno.banbox;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;\nimport org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.*;\nimport io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class ZenoBanBox extends JavaPlugin implements Listener {
    private static final MiniMessage MM = MiniMessage.miniMessage();
    private final Map<UUID, BanRecord> activeBans = new ConcurrentHashMap<>();
    private final Map<UUID, Location> originalLocations = new ConcurrentHashMap<>();
    private final Map<UUID, BukkitTask> voiceTasks = new ConcurrentHashMap<>();
    private File bansFile;
    private YamlConfiguration bansYaml;

    private record BanRecord(String name, String reason, long expiresAt) {
        boolean permanent() { return expiresAt <= 0L; }
        boolean expired() { return !permanent() && System.currentTimeMillis() >= expiresAt; }
        String durationText() { return permanent() ? "permanent" : Long.toString(Math.max(0, (expiresAt-System.currentTimeMillis())/1000)) + "s remaining"; }
    }

    @Override public void onEnable() {
        saveDefaultConfig();
        bansFile = new File(getDataFolder(), "bans.yml");
        loadBans();
        Bukkit.getPluginManager().registerEvents(this, this);
        for (Player p : Bukkit.getOnlinePlayers()) {
            BanRecord r = activeBans.get(p.getUniqueId());
            if (r != null) {
                Bukkit.getScheduler().runTask(this, () -> imprison(p, r, false));
            }
        }
        Bukkit.getScheduler().runTaskTimer(this, this::expireBans, 20L, 20L);
        getLogger().info("ZenoBanBox enabled. Loaded " + activeBans.size() + " active ban(s).");
    }

    @Override public void onDisable() {
        for (BukkitTask task : voiceTasks.values()) task.cancel();
        voiceTasks.clear();
        saveBans();
    }

    private void loadBans() {
        if (!bansFile.exists()) {
            try { getDataFolder().mkdirs(); bansFile.createNewFile(); }
            catch (IOException e) { getLogger().severe("Could not create bans.yml: " + e.getMessage()); }
        }
        bansYaml = YamlConfiguration.loadConfiguration(bansFile);
        ConfigurationSection sec = bansYaml.getConfigurationSection("bans");
        if (sec == null) return;
        for (String raw : sec.getKeys(false)) {
            try {
                UUID id = UUID.fromString(raw);
                String base = "bans." + raw + ".";
                BanRecord record = new BanRecord(
                        bansYaml.getString(base + "name", "Unknown"),
                        bansYaml.getString(base + "reason", "No reason provided"),
                        bansYaml.getLong(base + "expires-at", 0L));
                if (record.expired()) continue;
                activeBans.put(id, record);
                String locPath = base + "original";
                if (bansYaml.contains(locPath + ".world")) {
                    World w = Bukkit.getWorld(bansYaml.getString(locPath + ".world", ""));
                    if (w != null) originalLocations.put(id, new Location(w,
                            bansYaml.getDouble(locPath + ".x"), bansYaml.getDouble(locPath + ".y"),
                            bansYaml.getDouble(locPath + ".z"), (float)bansYaml.getDouble(locPath + ".yaw"),
                            (float)bansYaml.getDouble(locPath + ".pitch")));
                }
            } catch (IllegalArgumentException ignored) { }
        }
    }

    private void expireBans() {
        boolean changed = false;
        for (Map.Entry<UUID, BanRecord> entry : new ArrayList<>(activeBans.entrySet())) {
            if (!entry.getValue().expired()) continue;
            UUID id = entry.getKey();
            activeBans.remove(id);
            stopVoices(id);
            Player online = Bukkit.getPlayer(id);
            if (online != null) restore(online);
            else originalLocations.remove(id);
            changed = true;
        }
        if (changed) saveBans();
    }

    private void saveBans() {
        if (bansYaml == null) return;
        bansYaml.set("bans", null);
        for (Map.Entry<UUID, BanRecord> entry : activeBans.entrySet()) {
            String base = "bans." + entry.getKey() + ".";
            BanRecord r = entry.getValue();
            bansYaml.set(base + "name", r.name());
            bansYaml.set(base + "reason", r.reason());
            bansYaml.set(base + "expires-at", r.expiresAt());
            Location loc = originalLocations.get(entry.getKey());
            if (loc != null && loc.getWorld() != null) {
                bansYaml.set(base + "original.world", loc.getWorld().getName());
                bansYaml.set(base + "original.x", loc.getX());
                bansYaml.set(base + "original.y", loc.getY());
                bansYaml.set(base + "original.z", loc.getZ());
                bansYaml.set(base + "original.yaw", loc.getYaw());
                bansYaml.set(base + "original.pitch", loc.getPitch());
            }
        }
        try { bansYaml.save(bansFile); }
        catch (IOException e) { getLogger().severe("Could not save bans.yml: " + e.getMessage()); }
    }

    private Location boxLocation() {
        String worldName = getConfig().getString("ban-box.world", "");
        World world = Bukkit.getWorld(worldName == null ? "" : worldName);
        if (world == null || worldName == null || worldName.isBlank()) return null;
        return new Location(world, getConfig().getDouble("ban-box.x"), getConfig().getDouble("ban-box.y"),
                getConfig().getDouble("ban-box.z"), (float)getConfig().getDouble("ban-box.yaw"),
                (float)getConfig().getDouble("ban-box.pitch"));
    }

    private String msg(String path) { return getConfig().getString("messages." + path, ""); }
    private void send(CommandSender target, String message) {
        target.sendMessage(MM.deserialize(getConfig().getString("messages.prefix", "") + message));
    }
    private void sendPath(CommandSender target, String path) { send(target, msg(path)); }

    private boolean has(CommandSender sender, String permission) {
        if (sender.hasPermission(permission)) return true;
        sendPath(sender, "no-permission");
        return false;
    }

    private void imprison(Player player, BanRecord record, boolean saveOriginal) {
        Location box = boxLocation();
        if (box == null) {
            getLogger().warning("A banned player is online, but the Ban Box location is not set.");
            player.sendMessage(MM.deserialize(msg("no-box")));
            return;
        }
        if (saveOriginal) originalLocations.put(player.getUniqueId(), player.getLocation().clone());
        player.teleport(box);
        player.setVelocity(player.getVelocity().zero());
        player.setInvulnerable(true);
        player.setCollidable(false);
        player.setWalkSpeed(0f);
        player.setFlySpeed(0f);
        player.setAllowFlight(true);
        player.setFlying(true);
        player.setFoodLevel(20);
        player.setSaturation(20f);
        player.setFireTicks(0);
        player.showTitle(Title.title(
                MM.deserialize(msg("ban-title")),
                MM.deserialize(msg("ban-subtitle"), Placeholder.unparsed("reason", record.reason())),
                Title.Times.times(Duration.ofMillis(250), Duration.ofSeconds(5), Duration.ofMillis(500))));
        sendPath(player, "sent");
        startVoices(player);
    }

    private void restore(Player player) {
        stopVoices(player.getUniqueId());
        player.setInvulnerable(false);
        player.setCollidable(true);
        player.setWalkSpeed(0.2f);
        player.setFlySpeed(0.1f);
        player.setFlying(false);
        player.setAllowFlight(false);
        Location original = originalLocations.remove(player.getUniqueId());
        if (original != null && original.getWorld() != null) player.teleport(original);
        else {
            Location spawn = player.getWorld().getSpawnLocation();
            player.teleport(spawn);
        }
        sendPath(player, "released");
    }

    private void startVoices(Player player) {
        stopVoices(player.getUniqueId());
        long interval = Math.max(1L, getConfig().getLong("voices.interval-seconds", 30L)) * 20L;
        BukkitTask task = Bukkit.getScheduler().runTaskTimer(this, () -> {
            if (!player.isOnline() || !activeBans.containsKey(player.getUniqueId())) {
                stopVoices(player.getUniqueId());
                return;
            }
            List<Integer> configured = new ArrayList<>();
            for (int i=1; i<=5; i++) {
                String key = getConfig().getString("voices." + i, "");
                if (key != null && !key.isBlank()) configured.add(i);
            }
            if (configured.isEmpty()) return;
            int selected = configured.get(new Random().nextInt(configured.size()));
            String soundKey = getConfig().getString("voices." + selected, "");
            try {
                player.playSound(Sound.sound(Key.key(soundKey), Sound.Source.MASTER,
                        (float)getConfig().getDouble("voices.volume", 1.0),
                        (float)getConfig().getDouble("voices.pitch", 1.0)));
            } catch (Exception ex) {
                getLogger().warning("Invalid sound key for voice " + selected + ": " + soundKey);
            }
        }, 0L, interval);
        voiceTasks.put(player.getUniqueId(), task);
    }

    private void stopVoices(UUID id) {
        BukkitTask old = voiceTasks.remove(id);
        if (old != null) old.cancel();
    }

    private long parseDuration(String input) {
        if (input.equalsIgnoreCase("permanent") || input.equalsIgnoreCase("perm")) return 0L;
        if (input.length() < 2) return -1L;
        String unit = input.substring(input.length()-1).toLowerCase(Locale.ROOT);
        long amount;
        try { amount = Long.parseLong(input.substring(0, input.length()-1)); }
        catch (NumberFormatException e) { return -1L; }
        if (amount <= 0) return -1L;
        long multiplier = switch (unit) {
            case "s" -> 1000L;
            case "m" -> 60_000L;
            case "h" -> 3_600_000L;
            case "d" -> 86_400_000L;
            case "w" -> 604_800_000L;
            default -> -1L;
        };
        if (multiplier < 0 || amount > Long.MAX_VALUE / multiplier) return -1L;
        return System.currentTimeMillis() + amount * multiplier;
    }

    private String join(String[] args, int start, int end) {
        StringJoiner j = new StringJoiner(" ");
        for (int i=start; i<end; i++) j.add(args[i]);
        return j.toString();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (name.equals("zenoban")) {
            if (!has(sender, "zenobanbox.ban")) return true;
            if (args.length < 3) { sendPath(sender, "usage-ban"); return true; }
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null) { sendPath(sender, "unknown-player"); return true; }
            Location box = boxLocation();
            if (box == null) { sendPath(sender, "no-box"); return true; }
            long expires = parseDuration(args[args.length-1]);
            if (expires < 0) { sendPath(sender, "invalid-time"); return true; }
            String reason = join(args, 1, args.length-1);
            if (reason.isBlank()) reason = "No reason provided";
            UUID id = target.getUniqueId();
            originalLocations.put(id, target.getLocation().clone());
            BanRecord record = new BanRecord(target.getName(), reason, expires);
            activeBans.put(id, record);
            saveBans();
            imprison(target, record, false);
            send(sender, msg("staff-ban").replace("{player}", target.getName())
                    .replace("{reason}", reason).replace("{duration}", record.permanent() ? "permanent" : args[args.length-1]));
            return true;
        }
        if (name.equals("zenounban")) {
            if (!has(sender, "zenobanbox.unban")) return true;
            if (args.length != 1) { sendPath(sender, "usage-unban"); return true; }
            OfflinePlayer offline = Bukkit.getOfflinePlayer(args[0]);
            UUID id = offline.getUniqueId();
            BanRecord record = activeBans.remove(id);
            if (record == null) { sendPath(sender, "not-banned"); return true; }
            stopVoices(id);
            Player online = Bukkit.getPlayer(id);
            if (online != null) restore(online);
            else originalLocations.remove(id);
            saveBans();
            send(sender, msg("staff-unban").replace("{player}", record.name()));
            return true;
        }
        if (name.equals("zenobanbox")) {
            if (!has(sender, "zenobanbox.admin")) return true;
            if (args.length == 0) { sender.sendMessage("/zenobanbox set | delete | sound <1-5> [sound-key] | reload"); return true; }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "set" -> {
                    if (!(sender instanceof Player p)) { sender.sendMessage("Only a player can set the Ban Box location."); return true; }
                    Location l = p.getLocation();
                    getConfig().set("ban-box.world", l.getWorld().getName());
                    getConfig().set("ban-box.x", l.getX());
                    getConfig().set("ban-box.y", l.getY());
                    getConfig().set("ban-box.z", l.getZ());
                    getConfig().set("ban-box.yaw", l.getYaw());
                    getConfig().set("ban-box.pitch", l.getPitch());
                    saveConfig(); sendPath(sender, "box-set"); return true;
                }
                case "delete", "remove" -> {
                    getConfig().set("ban-box.world", "");
                    saveConfig(); sendPath(sender, "box-delete"); return true;
                }
                case "sound" -> {
                    if (args.length < 2) { sender.sendMessage("/zenobanbox sound <1-5> [namespace:sound_event]"); return true; }
                    int number;
                    try { number = Integer.parseInt(args[1]); } catch (NumberFormatException e) { sender.sendMessage("Voice number must be 1-5."); return true; }
                    if (number < 1 || number > 5) { sender.sendMessage("Voice number must be 1-5."); return true; }
                    if (args.length >= 3) {
                        String key = args[2];
                        try { Key.key(key); } catch (Exception e) { sender.sendMessage("Invalid sound key."); return true; }
                        getConfig().set("voices." + number, key);
                        saveConfig();
                        send(sender, msg("sound-set").replace("{number}", Integer.toString(number)).replace("{sound}", key));
                    } else if (sender instanceof Player p) {
                        String key = getConfig().getString("voices." + number, "");
                        if (key == null || key.isBlank()) { sender.sendMessage("No sound configured for voice " + number + "."); return true; }
                        try {
                            p.playSound(Sound.sound(Key.key(key), Sound.Source.MASTER,
                                    (float)getConfig().getDouble("voices.volume",1.0),
                                    (float)getConfig().getDouble("voices.pitch",1.0)));
                            send(sender, msg("sound-test").replace("{number}", Integer.toString(number)));
                        } catch (Exception e) { sender.sendMessage("Invalid sound key: " + key); }
                    } else sender.sendMessage("Set a sound using /zenobanbox sound " + number + " <sound-key>.");
                    return true;
                }
                case "reload" -> { reloadConfig(); sendPath(sender, "reloaded"); return true; }
                default -> { sender.sendMessage("/zenobanbox set | delete | sound <1-5> [sound-key] | reload"); return true; }
            }
        }
        return true;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoin(PlayerJoinEvent e) {
        BanRecord r = activeBans.get(e.getPlayer().getUniqueId());
        if (r == null) return;
        if (r.expired()) {
            activeBans.remove(e.getPlayer().getUniqueId());
            originalLocations.remove(e.getPlayer().getUniqueId());
            saveBans();
            return;
        }
        Bukkit.getScheduler().runTask(this, () -> imprison(e.getPlayer(), r, false));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onLogin(PlayerLoginEvent e) {
        BanRecord r = activeBans.get(e.getPlayer().getUniqueId());
        if (r == null) return;
        if (r.expired()) {
            activeBans.remove(e.getPlayer().getUniqueId());
            originalLocations.remove(e.getPlayer().getUniqueId());
            saveBans();
        }
        // Do not deny login: send them back into the Ban Box on join.
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (!activeBans.containsKey(e.getPlayer().getUniqueId())) return;
        if (e.getTo() == null) return;
        if (e.getFrom().getBlockX()!=e.getTo().getBlockX() ||
                e.getFrom().getBlockY()!=e.getTo().getBlockY() ||
                e.getFrom().getBlockZ()!=e.getTo().getBlockZ()) {
            Location box = boxLocation();
            if (box != null) e.setTo(box);
        }
    }

    private boolean banned(Player p) { return activeBans.containsKey(p.getUniqueId()); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void onBreak(BlockBreakEvent e) { if (banned(e.getPlayer())) { e.setCancelled(true); sendPath(e.getPlayer(),"blocked"); } }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void onPlace(BlockPlaceEvent e) { if (banned(e.getPlayer())) { e.setCancelled(true); sendPath(e.getPlayer(),"blocked"); } }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void onInteract(PlayerInteractEvent e) { if (banned(e.getPlayer())) { e.setCancelled(true); } }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void onInteractEntity(PlayerInteractEntityEvent e) { if (banned(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void onDamage(EntityDamageEvent e) { if (e.getEntity() instanceof Player p && banned(p)) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void onPickup(EntityPickupItemEvent e) { if (e.getEntity() instanceof Player p && banned(p)) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void onDrop(PlayerDropItemEvent e) { if (banned(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void onInventory(InventoryClickEvent e) { if (e.getWhoClicked() instanceof Player p && banned(p)) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void onInventoryDrag(InventoryDragEvent e) { if (e.getWhoClicked() instanceof Player p && banned(p)) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void onSwap(PlayerSwapHandItemsEvent e) { if (banned(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void onConsume(PlayerItemConsumeEvent e) { if (banned(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void onChat(AsyncChatEvent e) { if (banned(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void onCommand(PlayerCommandPreprocessEvent e) {
        if (!banned(e.getPlayer())) return;
        e.setCancelled(true);
        sendPath(e.getPlayer(), "blocked");
    }
}
