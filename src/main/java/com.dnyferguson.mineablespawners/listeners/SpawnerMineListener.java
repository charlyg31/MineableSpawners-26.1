package com.dnyferguson.mineablespawners.listeners;

import com.cryptomorin.xseries.XMaterial;
import com.dnyferguson.mineablespawners.MineableSpawners;
import com.dnyferguson.mineablespawners.utils.Chat;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.text.DecimalFormat;
import java.util.*;

public class SpawnerMineListener implements Listener {
    private final MineableSpawners plugin;
    private final Set<Location> minedSpawners = new HashSet<>();
    private final Map<String, Double> permissionChances = new HashMap<>();
    private final Map<EntityType, Double> prices = new HashMap<>();
    private boolean allSamePrice = false;
    private double globalPrice = 0;
    private final DecimalFormat df = new DecimalFormat("##.##");

    public SpawnerMineListener(MineableSpawners plugin) {
        this.plugin = plugin;
        for (String line : plugin.getConfigurationHandler().getList("mining", "perm-based-chances")) {
            String[] args = line.split(":");
            try {
                permissionChances.put(args[0], Double.parseDouble(args[1]));
            } catch (Exception ignore) {}
        }
        for (String line : plugin.getConfigurationHandler().getList("mining", "prices")) {
            try {
                String[] args = line.split(":");
                if (args[0].equalsIgnoreCase("all")) {
                    allSamePrice = true;
                    globalPrice = Double.parseDouble(args[1]);
                    break;
                }
                prices.put(EntityType.valueOf(args[0].toUpperCase()), Double.parseDouble(args[1]));
            } catch (Exception ignore) {
                plugin.getLogger().info("Error with mining price \"" + line + "\"");
            }
        }
    }

    /** Warning effect (Mining Fatigue + sound) */
    private void playEffect(Player player) {
        int duration = 20 * 5; // 5 seconds
        int level = 10;        // intensity level
        player.addPotionEffect(new PotionEffect(PotionEffectType.MINING_FATIGUE, duration, level));
        player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1, 1);
    }

    /** Send message if not empty */
    private void sendIfNotEmpty(Player player, String msg) {
        if (msg != null && !msg.trim().isEmpty()) {
            player.sendMessage(ChatColor.translateAlternateColorCodes('&', msg));
        }
    }

    /** Show title if it has two lines */
    private void sendTitle(Player player, List<String> title) {
        if (title != null && title.size() >= 2) {
            player.sendTitle(
                    ChatColor.translateAlternateColorCodes('&', title.get(0)),
                    ChatColor.translateAlternateColorCodes('&', title.get(1)),
                    10, 40, 10
            );
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSpawnerMine(BlockBreakEvent e) {
        if (e.isCancelled()) return;

        Block block = e.getBlock();
        if (block.getType() != XMaterial.SPAWNER.get()) return;

        Location loc = block.getLocation();
        CreatureSpawner spawner = (CreatureSpawner) block.getState();
        EntityType entityType = spawner.getSpawnedType();

        if (!plugin.getConfigurationHandler().getBoolean("mining", "drop-exp") || minedSpawners.contains(loc)) {
            e.setExpToDrop(0);
        }

        Player player = e.getPlayer();
        boolean bypassing = player.getGameMode().equals(GameMode.CREATIVE) || player.hasPermission("mineablespawners.bypass");
        if (bypassing) {
            giveSpawner(e, entityType, loc, player, block, 0);
            return;
        }

        // blacklisted world
        if (plugin.getConfigurationHandler().getList("mining", "blacklisted-worlds").contains(player.getWorld().getName())) {
            handleStillBreak(e, player,
                    plugin.getConfigurationHandler().getMessage("mining", "blacklisted"),
                    "blacklisted-world");
            playEffect(player);
            return;
        }

        // permissions
        if (plugin.getConfigurationHandler().getBoolean("mining", "require-permission") && !player.hasPermission("mineablespawners.mine")) {
            handleStillBreak(e, player,
                    plugin.getConfigurationHandler().getMessage("mining", "no-permission"),
                    plugin.getConfigurationHandler().getMessage("mining", "requirements.permission"));
            playEffect(player);
            return;
        }
        if (plugin.getConfigurationHandler().getBoolean("mining", "require-individual-permission")) {
            assert entityType != null;
            if (!player.hasPermission("mineablespawners.mine." + entityType.name().toLowerCase())) {
                handleStillBreak(e, player,
                        plugin.getConfigurationHandler().getMessage("mining", "no-individual-permission"),
                        plugin.getConfigurationHandler().getMessage("mining", "requirements.individual-permission"));
                playEffect(player);
                return;
            }
        }

        // tool
        Material tool = player.getInventory().getItemInMainHand().getType();
        if (!plugin.getConfigurationHandler().getList("mining", "tools").contains(tool.name())) {
            handleStillBreak(e, player,
                    plugin.getConfigurationHandler().getMessage("mining", "wrong-tool"),
                    plugin.getConfigurationHandler().getMessage("mining", "requirements.wrong-tool"));
            playEffect(player);
            return;
        }

        // silktouch
        ItemStack itemInHand = player.getInventory().getItemInMainHand();
        if (plugin.getConfigurationHandler().getBoolean("mining", "require-silktouch") && !player.hasPermission("mineablespawners.nosilk")) {
            int silkTouchLevel = itemInHand.getEnchantmentLevel(Enchantment.SILK_TOUCH);
            if (plugin.getConfigurationHandler().getBoolean("mining", "require-silktouch-level")) {
                int requiredLevel = plugin.getConfigurationHandler().getInteger("mining", "required-level");
                if (silkTouchLevel < requiredLevel) {
                    handleStillBreak(e, player,
                            plugin.getConfigurationHandler().getMessage("mining", "not-level-required"),
                            plugin.getConfigurationHandler().getMessage("mining", "requirements.silktouch-level"));
                    playEffect(player);
                    return;
                }
            } else if (silkTouchLevel < 1) {
                handleStillBreak(e, player,
                        plugin.getConfigurationHandler().getMessage("mining", "no-silktouch"),
                        plugin.getConfigurationHandler().getMessage("mining", "requirements.silktouch"));
                playEffect(player);
                return;
            }
        }

        // charge
        double cost = 0;
        if (plugin.getEcon() != null && plugin.getConfigurationHandler().getBoolean("mining", "charge")) {
            cost = allSamePrice ? globalPrice : prices.getOrDefault(entityType, 0.0);
            if (!plugin.getEcon().withdrawPlayer(player, cost).transactionSuccess()) {
                String missing = df.format(cost - plugin.getEcon().getBalance(player));
                handleStillBreak(e, player,
                        plugin.getConfigurationHandler().getMessage("mining", "not-enough-money")
                                .replace("%missing%", missing).replace("%cost%", cost + ""),
                        "not-enough-money");
                playEffect(player);
                return;
            }
        }

        // chance
        double dropChance = plugin.getConfigurationHandler().getDouble("mining", "chance") / 100;
        if (plugin.getConfigurationHandler().getBoolean("mining", "use-perm-based-chances") && !permissionChances.isEmpty()) {
            for (String perm : permissionChances.keySet()) {
                if (player.hasPermission(perm)) {
                    dropChance = permissionChances.get(perm) / 100;
                    break;
                }
            }
        }
        if (dropChance != 1 && Math.random() >= dropChance) {
            handleStillBreak(e, player,
                    plugin.getConfigurationHandler().getMessage("mining", "out-of-luck"),
                    "chance-failed");
            playEffect(player);
            return;
        }

        // all conditions passed → give spawner
        giveSpawner(e, entityType, loc, player, block, cost);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSpawnerInteract(PlayerInteractEvent e) {
        Block block = e.getClickedBlock();
        if (block == null || block.getType() != XMaterial.SPAWNER.get()) return;

        Player player = e.getPlayer();
        CreatureSpawner spawner = (CreatureSpawner) block.getState();
        EntityType entityType = spawner.getSpawnedType();

        if (player.getGameMode() == GameMode.CREATIVE || player.hasPermission("mineablespawners.bypass")) {
            return;
        }

        if (plugin.getConfigurationHandler().getList("mining", "blacklisted-worlds").contains(player.getWorld().getName())) {
            handleStillBreak(null, player,
                    plugin.getConfigurationHandler().getMessage("mining", "blacklisted"),
                    "blacklisted-world");
            playEffect(player);
            e.setCancelled(true);
            return;
        }

        if (plugin.getConfigurationHandler().getBoolean("mining", "require-permission") && !player.hasPermission("mineablespawners.mine")) {
            handleStillBreak(null, player,
                    plugin.getConfigurationHandler().getMessage("mining", "no-permission"),
                    plugin.getConfigurationHandler().getMessage("mining", "requirements.permission"));
            playEffect(player);
            e.setCancelled(true);
            return;
        }

        if (plugin.getConfigurationHandler().getBoolean("mining", "require-individual-permission")) {
            String perm = "mineablespawners.mine." + entityType.name().toLowerCase();
            if (!player.hasPermission(perm)) {
                handleStillBreak(null, player,
                        plugin.getConfigurationHandler().getMessage("mining", "no-individual-permission"),
                        plugin.getConfigurationHandler().getMessage("mining", "requirements.individual-permission"));
                playEffect(player);
                e.setCancelled(true);
                return;
            }
        }

        ItemStack itemInHand = player.getInventory().getItemInMainHand();
        Material tool = itemInHand.getType();
        List<String> allowedTools = plugin.getConfig().getStringList("mining.tools");
        if (!allowedTools.contains(tool.name())) {
            handleStillBreak(null, player,
                    plugin.getConfig().getString("mining.warn-tools.message"),
                    plugin.getConfigurationHandler().getMessage("mining", "requirements.wrong-tool"));
            sendTitle(player, plugin.getConfig().getStringList("mining.warn-tools.title"));
            playEffect(player);
            e.setCancelled(true);
            return;
        }
        if (plugin.getConfig().getBoolean("mining.require-silktouch") && !player.hasPermission("mineablespawners.nosilk")) {
            int silkTouchLevel = itemInHand.getEnchantmentLevel(Enchantment.SILK_TOUCH);
            if (silkTouchLevel < 1) {
                handleStillBreak(null, player,
                        plugin.getConfig().getString("mining.warn-silktouch.message"),
                        plugin.getConfigurationHandler().getMessage("mining", "requirements.silktouch"));
                sendTitle(player, plugin.getConfig().getStringList("mining.warn-silktouch.title"));
                playEffect(player);
                e.setCancelled(true);
            }
        }
    }

    private void giveSpawner(BlockBreakEvent e, EntityType entityType, Location loc, Player player, Block block, double cost) {
        ItemStack item = MineableSpawners.getApi().getSpawnerFromEntityType(entityType);

        if (cost > 0) {
            player.sendMessage(plugin.getConfigurationHandler().getMessage("mining", "transaction-success")
                    .replace("%type%", Chat.uppercaseStartingLetters(entityType.name()))
                    .replace("%cost%", df.format(cost))
                    .replace("%balance%", df.format(plugin.getEcon().getBalance(player))));
        }

        if (plugin.getConfigurationHandler().getBoolean("mining", "drop-to-inventory")) {
            if (player.getInventory().firstEmpty() == -1) {
                e.setCancelled(true);
                player.sendMessage(plugin.getConfigurationHandler().getMessage("mining", "inventory-full"));
                return;
            }
            minedSpawners.add(loc);
            player.getInventory().addItem(item);
            block.getDrops().clear();
            return;
        }

        minedSpawners.add(loc);
        loc.getWorld().dropItemNaturally(loc, item);
    }

    private void handleStillBreak(BlockBreakEvent e, Player player, String msg, String reason) {
        if (!plugin.getConfigurationHandler().getBoolean("mining", "still-break")) {
            if (e != null) e.setCancelled(true); // بلاک شکسته نشه
            sendIfNotEmpty(player, Chat.format(msg)); // پیام خطا بیاد
            return;
        } else {
            if (e != null) {
                e.setCancelled(true);
                e.getBlock().setType(Material.AIR); // بلاک حذف بشه بدون دراپ
            }
        }
        if ( msg.isEmpty() ) return;
        player.sendMessage(plugin.getConfigurationHandler().getMessage("mining", "still-break")
                .replace("%requirement%", reason));
    }
}

