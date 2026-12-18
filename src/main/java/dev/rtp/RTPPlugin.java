package dev.rtp;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/** RTP: random teleport GUI + per-world restrictions, all in one file. */
public final class RTPPlugin extends JavaPlugin {

    // ===================================================================
    // Default config.yml (written to plugins/RTP/config.yml on first run)
    // ===================================================================
    private static final String DEFAULT_CONFIG = """
            # Worlds (Multiverse names) where players are ALLOWED to run /rtp.
            # In any other world /rtp is blocked.
            # Players with rtp.bypass.world can use it everywhere.
            allowed-worlds:
              - world
              - world_nether
              - world_the_end

            # Commands below only work in the worlds listed here.
            # Add aliases too (e.g. enderchest) if you want them blocked as well.
            # Players with rtp.bypass.commands can use them everywhere.
            command-restrictions:
              enabled: true
              allowed-worlds:
                - world
              blocked-commands:
                - shardshop
                - shop
                - ec
                - setting
                - settings
                - ah

            # Target areas of the random teleport
            dimensions:
              overworld:
                enabled: true
                world: world
                min-x: -5000
                max-x: 5000
                min-z: -5000
                max-z: 5000
                min-y: 0
                max-y: 320
              nether:
                enabled: true
                world: world_nether
                min-x: -2500
                max-x: 2500
                min-z: -2500
                max-z: 2500
                min-y: 32
                max-y: 120
              end:
                enabled: true
                world: world_the_end
                min-x: -5000
                max-x: 5000
                min-z: -5000
                max-z: 5000
                min-y: 40
                max-y: 256

            teleport:
              countdown-seconds: 5
              move-cancel-distance: 2.0
              max-location-attempts: 80

            # GUI (MiniMessage format)
            gui:
              title: "<dark_gray>RANDOM TELEPORT"
              rows: 3
              items:
                overworld:
                  slot: 11
                  material: GRASS_BLOCK
                  display-name: "Overworld"
                  name: "<green><bold>OVERWORLD"
                  lore:
                    - "<white>CLICK TO TELEPORT TO RANDOM LOCATION"
                nether:
                  slot: 13
                  material: NETHERRACK
                  display-name: "Nether"
                  name: "<green><bold>NETHER"
                  lore:
                    - "<white>CLICK TO TELEPORT TO RANDOM LOCATION"
                end:
                  slot: 15
                  material: END_STONE
                  display-name: "End"
                  name: "<green><bold>END"
                  lore:
                    - "<white>CLICK TO TELEPORT TO RANDOM LOCATION"

            # Messages. Placeholders: {seconds} {dimension} {x} {y} {z} {command} {list}
            # Leave a message empty ("") to disable it.
            messages:
              prefix: "<gray>[<green>RTP</green>] "
              world-not-allowed: "<red>You can't use /rtp in this world."
              command-blocked: "<red>You can't use /{command} in this world."
              dimension-disabled: "<red>This destination is disabled."
              world-not-loaded: "<red>The destination world is not loaded."
              already-teleporting: "<red>You are already teleporting."
              countdown: "<yellow>Teleporting in <white>{seconds}</white>s... don't move!"
              cancelled: "<red>Teleport cancelled because you moved."
              searching: "<gray>Searching for a safe location in the <white>{dimension}</white>..."
              failed: "<red>Couldn't find a safe location, try again."
              success: "<green>Teleported to <white>{x}, {y}, {z}</white>."
              unknown-destination: "<red>Unknown destination. Use: {list}"
              players-only: "<red>Only players can use this command."
              reloaded: "<green>Config reloaded."
            """;

    private static final Set<Material> UNSAFE = Set.of(
            Material.LAVA, Material.WATER, Material.FIRE, Material.SOUL_FIRE,
            Material.CACTUS, Material.MAGMA_BLOCK, Material.CAMPFIRE, Material.SOUL_CAMPFIRE,
            Material.COBWEB, Material.SWEET_BERRY_BUSH, Material.POWDER_SNOW,
            Material.WITHER_ROSE, Material.POINTED_DRIPSTONE, Material.BEDROCK);

    private final MiniMessage mm = MiniMessage.miniMessage();
    private final Map<String, Dimension> dimensions = new LinkedHashMap<>();
    private final Set<UUID> active = new HashSet<>();

    // ===================================================================
    // Lifecycle
    // ===================================================================
    @Override
    public void onEnable() {
        writeDefaultConfig();
        loadSettings();

        getServer().getPluginManager().registerEvents(new Gui(), this);
        getServer().getPluginManager().registerEvents(new CommandRestriction(), this);

        PluginCommand cmd = getCommand("rtp");
        if (cmd != null) {
            Cmd handler = new Cmd();
            cmd.setExecutor(handler);
            cmd.setTabCompleter(handler);
        }
    }

    private void writeDefaultConfig() {
        File file = new File(getDataFolder(), "config.yml");
        if (file.exists()) return;
        try {
            getDataFolder().mkdirs();
            Files.writeString(file.toPath(), DEFAULT_CONFIG, StandardCharsets.UTF_8);
        } catch (IOException e) {
            getLogger().severe("Could not write config.yml: " + e.getMessage());
        }
    }

    private void loadSettings() {
        reloadConfig();
        dimensions.clear();
        ConfigurationSection sec = getConfig().getConfigurationSection("dimensions");
        if (sec == null) return;
        for (String key : sec.getKeys(false)) {
            ConfigurationSection s = sec.getConfigurationSection(key);
            if (s != null) dimensions.put(key.toLowerCase(Locale.ROOT), Dimension.fromConfig(key, s));
        }
    }

    // ===================================================================
    // Helpers
    // ===================================================================
    private Dimension dimension(String key) {
        return key == null ? null : dimensions.get(key.toLowerCase(Locale.ROOT));
    }

    private Collection<Dimension> dimensions() {
        return dimensions.values();
    }

    private boolean canUseHere(Player p) {
        if (p.hasPermission("rtp.bypass.world")) return true;
        return listContains(getConfig().getStringList("allowed-worlds"), p.getWorld().getName());
    }

    private static boolean listContains(List<String> list, String value) {
        for (String s : list) {
            if (s.equalsIgnoreCase(value)) return true;
        }
        return false;
    }

    private String displayName(Dimension d) {
        return getConfig().getString("gui.items." + d.key() + ".display-name", d.key());
    }

    private Component message(String path, String... repl) {
        String raw = getConfig().getString("messages." + path, "");
        if (raw.isEmpty()) return null;
        for (int i = 0; i + 1 < repl.length; i += 2) {
            raw = raw.replace("{" + repl[i] + "}", repl[i + 1]);
        }
        return mm.deserialize(getConfig().getString("messages.prefix", "") + raw);
    }

    private void send(CommandSender to, String path, String... repl) {
        Component c = message(path, repl);
        if (c != null) to.sendMessage(c);
    }

    private void actionBar(Player to, String path, String... repl) {
        Component c = message(path, repl);
        if (c != null) to.sendActionBar(c);
    }

    // ===================================================================
    // Dimension
    // ===================================================================
    private record Dimension(String key, boolean enabled, String world,
                             int minX, int maxX, int minZ, int maxZ, int minY, int maxY) {

        static Dimension fromConfig(String key, ConfigurationSection s) {
            int x1 = s.getInt("min-x", -1000), x2 = s.getInt("max-x", 1000);
            int z1 = s.getInt("min-z", -1000), z2 = s.getInt("max-z", 1000);
            int y1 = s.getInt("min-y", 0), y2 = s.getInt("max-y", 320);
            return new Dimension(key.toLowerCase(Locale.ROOT), s.getBoolean("enabled", true),
                    s.getString("world", "world"),
                    Math.min(x1, x2), Math.max(x1, x2),
                    Math.min(z1, z2), Math.max(z1, z2),
                    Math.min(y1, y2), Math.max(y1, y2));
        }
    }

    // ===================================================================
    // /rtp command
    // ===================================================================
    private final class Cmd implements CommandExecutor, TabCompleter {

        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (args.length >= 1 && args[0].equalsIgnoreCase("reload")) {
                if (!sender.hasPermission("rtp.admin")) return true;
                loadSettings();
                send(sender, "reloaded");
                return true;
            }

            if (!(sender instanceof Player player)) {
                send(sender, "players-only");
                return true;
            }

            if (!canUseHere(player)) {
                send(player, "world-not-allowed");
                return true;
            }

            if (args.length == 0) {
                openGui(player);
                return true;
            }

            Dimension dim = dimension(args[0]);
            if (dim == null) {
                String list = dimensions().stream().map(Dimension::key).collect(Collectors.joining(", "));
                send(player, "unknown-destination", "list", list);
                return true;
            }
            startTeleport(player, dim);
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (args.length != 1) return List.of();
            List<String> out = new ArrayList<>();
            for (Dimension d : dimensions()) {
                if (d.enabled()) out.add(d.key());
            }
            if (sender.hasPermission("rtp.admin")) out.add("reload");
            String typed = args[0].toLowerCase(Locale.ROOT);
            out.removeIf(s -> !s.startsWith(typed));
            return out;
        }
    }

    // ===================================================================
    // GUI
    // ===================================================================
    private static final class Holder implements InventoryHolder {
        final Map<Integer, String> slots = new HashMap<>();
        Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static Component noItalic(Component c) {
        return c.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    private void openGui(Player player) {
        ConfigurationSection g = getConfig().getConfigurationSection("gui");
        if (g == null) return;

        int rows = Math.max(1, Math.min(6, g.getInt("rows", 3)));
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, rows * 9,
                mm.deserialize(g.getString("title", "<dark_gray>RANDOM TELEPORT")));
        holder.inventory = inv;

        for (Dimension d : dimensions()) {
            if (!d.enabled()) continue;
            ConfigurationSection s = g.getConfigurationSection("items." + d.key());
            if (s == null) continue;

            int slot = s.getInt("slot", -1);
            if (slot < 0 || slot >= rows * 9) continue;

            Material mat = Material.matchMaterial(s.getString("material", "STONE"));
            if (mat == null || !mat.isItem()) mat = Material.STONE;

            ItemStack item = new ItemStack(mat);
            ItemMeta meta = item.getItemMeta();
            meta.displayName(noItalic(mm.deserialize(s.getString("name", d.key()))));
            List<Component> lore = new ArrayList<>();
            for (String line : s.getStringList("lore")) {
                lore.add(noItalic(mm.deserialize(line)));
            }
            meta.lore(lore);
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            item.setItemMeta(meta);

            inv.setItem(slot, item);
            holder.slots.put(slot, d.key());
        }
        player.openInventory(inv);
    }

    private final class Gui implements Listener {

        @EventHandler
        public void onClick(InventoryClickEvent e) {
            if (!(e.getView().getTopInventory().getHolder() instanceof Holder holder)) return;
            e.setCancelled(true);

            if (!(e.getWhoClicked() instanceof Player player)) return;
            if (e.getClickedInventory() != e.getView().getTopInventory()) return;

            String key = holder.slots.get(e.getSlot());
            if (key == null) return;
            Dimension dim = dimension(key);
            if (dim == null) return;

            player.closeInventory();
            if (!canUseHere(player)) {
                send(player, "world-not-allowed");
                return;
            }
            startTeleport(player, dim);
        }

        @EventHandler
        public void onDrag(InventoryDragEvent e) {
            if (e.getView().getTopInventory().getHolder() instanceof Holder) e.setCancelled(true);
        }
    }

    // ===================================================================
    // Command restrictions (shop, ah, ec, ... only in allowed worlds)
    // ===================================================================
    private final class CommandRestriction implements Listener {

        @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
        public void onCommand(PlayerCommandPreprocessEvent e) {
            var cfg = getConfig();
            if (!cfg.getBoolean("command-restrictions.enabled", true)) return;

            Player player = e.getPlayer();
            if (player.hasPermission("rtp.bypass.commands")) return;

            String msg = e.getMessage().trim();
            if (msg.startsWith("/")) msg = msg.substring(1);
            String label = msg.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
            int colon = label.lastIndexOf(':'); // "essentials:ec" -> "ec"
            if (colon >= 0) label = label.substring(colon + 1);
            if (label.isEmpty()) return;

            if (!listContains(cfg.getStringList("command-restrictions.blocked-commands"), label)) return;
            if (listContains(cfg.getStringList("command-restrictions.allowed-worlds"),
                    player.getWorld().getName())) return;

            e.setCancelled(true);
            send(player, "command-blocked", "command", label);
        }
    }

    // ===================================================================
    // Teleport: countdown + safe location search
    // ===================================================================
    private void startTeleport(Player player, Dimension dim) {
        UUID id = player.getUniqueId();

        if (!dim.enabled()) {
            send(player, "dimension-disabled");
            return;
        }
        World target = Bukkit.getWorld(dim.world());
        if (target == null) {
            send(player, "world-not-loaded");
            return;
        }
        if (!active.add(id)) {
            send(player, "already-teleporting");
            return;
        }

        int seconds = Math.max(0, getConfig().getInt("teleport.countdown-seconds", 5));
        double maxMove = getConfig().getDouble("teleport.move-cancel-distance", 2.0);
        int attempts = Math.max(1, getConfig().getInt("teleport.max-location-attempts", 80));

        if (seconds == 0) {
            beginSearch(player, dim, target, attempts);
            return;
        }

        Location origin = player.getLocation().clone();
        new BukkitRunnable() {
            int ticksLeft = seconds * 20;
            int lastShown = -1;

            @Override
            public void run() {
                if (!player.isOnline()) {
                    active.remove(id);
                    cancel();
                    return;
                }
                Location now = player.getLocation();
                if (now.getWorld() != origin.getWorld() || now.distance(origin) > maxMove) {
                    active.remove(id);
                    cancel();
                    send(player, "cancelled");
                    return;
                }
                if (ticksLeft <= 0) {
                    cancel();
                    beginSearch(player, dim, target, attempts);
                    return;
                }
                int secLeft = (int) Math.ceil(ticksLeft / 20.0);
                if (secLeft != lastShown) {
                    lastShown = secLeft;
                    actionBar(player, "countdown", "seconds", String.valueOf(secLeft));
                }
                ticksLeft -= 5;
            }
        }.runTaskTimer(this, 0L, 5L);
    }

    private void beginSearch(Player player, Dimension dim, World world, int attempts) {
        send(player, "searching", "dimension", displayName(dim));
        search(player, dim, world, attempts);
    }

    private void search(Player player, Dimension dim, World world, int attemptsLeft) {
        UUID id = player.getUniqueId();
        if (!player.isOnline()) {
            active.remove(id);
            return;
        }
        if (attemptsLeft <= 0) {
            active.remove(id);
            send(player, "failed");
            return;
        }

        ThreadLocalRandom r = ThreadLocalRandom.current();
        int x = r.nextInt(dim.minX(), dim.maxX() + 1);
        int z = r.nextInt(dim.minZ(), dim.maxZ() + 1);

        world.getChunkAtAsync(x >> 4, z >> 4).thenAccept(chunk -> {
            Location loc = findSafe(world, dim, x, z);
            if (loc == null) {
                search(player, dim, world, attemptsLeft - 1);
                return;
            }
            player.teleportAsync(loc).thenAccept(ok -> {
                active.remove(id);
                if (ok) {
                    send(player, "success",
                            "dimension", displayName(dim),
                            "x", String.valueOf(loc.getBlockX()),
                            "y", String.valueOf(loc.getBlockY()),
                            "z", String.valueOf(loc.getBlockZ()));
                } else {
                    send(player, "failed");
                }
            });
        }).exceptionally(t -> {
            active.remove(id);
            send(player, "failed");
            return null;
        });
    }

    private Location findSafe(World world, Dimension dim, int x, int z) {
        int minY = Math.max(dim.minY(), world.getMinHeight());
        int maxY = Math.min(dim.maxY(), world.getMaxHeight() - 1);

        Location loc;
        if (world.getEnvironment() == World.Environment.NETHER) {
            // The nether has a bedrock roof: scan the column from the top down for a cave floor.
            loc = null;
            for (int y = maxY - 2; y >= minY && loc == null; y--) {
                loc = checkSpot(world, x, y, z, minY, maxY);
            }
        } else {
            // Overworld / End: top-most block of the column (void columns are rejected).
            int top = world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
            loc = checkSpot(world, x, top, z, minY, maxY);
        }

        if (loc != null && !world.getWorldBorder().isInside(loc)) return null;
        return loc;
    }

    /** groundY is the block to stand on; the player's feet end up at groundY + 1. */
    private Location checkSpot(World world, int x, int groundY, int z, int minY, int maxY) {
        int feetY = groundY + 1;
        if (groundY < minY || feetY + 1 > maxY) return null;

        Block ground = world.getBlockAt(x, groundY, z);
        if (!ground.getType().isSolid() || UNSAFE.contains(ground.getType())) return null;
        if (!isClear(world.getBlockAt(x, feetY, z)) || !isClear(world.getBlockAt(x, feetY + 1, z))) return null;

        float yaw = ThreadLocalRandom.current().nextFloat() * 360f;
        return new Location(world, x + 0.5, feetY, z + 0.5, yaw, 0f);
    }

    private boolean isClear(Block b) {
        return b.isPassable() && !b.isLiquid() && !UNSAFE.contains(b.getType());
    }
}
