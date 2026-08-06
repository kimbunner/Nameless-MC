package org.bukkit.craftbukkit.nameless;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.ChunkGenerator;
import java.util.logging.Logger;
import org.bukkit.command.CommandSender;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventManager;
import io.papermc.paper.plugin.lifecycle.event.handler.configuration.LifecycleEventHandlerConfiguration;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.PluginLoader;
import org.bukkit.plugin.PluginBase;
import org.bukkit.plugin.PluginLoadOrder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public final class NamelessAC {
    private static final double MAX_HORIZONTAL_DISTANCE = 0.75D;
    private static final double MAX_VERTICAL_DISTANCE = 0.35D;
    private static double clickWindowMillis = 100L;
    private static final long ATTACK_WINDOW_MILLIS = 150L;
    private static final double MAX_REACH_DISTANCE = 4.5D;
    private static final ConcurrentHashMap<UUID, Integer> VIOLATIONS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, Long> LAST_CLICK_TIMESTAMPS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, Long> LAST_ATTACK_TIMESTAMPS = new ConcurrentHashMap<>();
    private static boolean webhookEnabled = false;
    private static String webhookUrl = "";
    private static boolean enabled = true; // runtime toggle
    private static org.bukkit.craftbukkit.CraftServer serverRef = null;

    private NamelessAC() {
    }

    public static void initialize(org.bukkit.craftbukkit.CraftServer craftServer) {
        boolean enabled = craftServer.isNamelessACEnabled();
        webhookEnabled = craftServer.isNamelessACWebhookEnabled();
        webhookUrl = craftServer.getNamelessACWebhookUrl();
        if (!enabled) {
            craftServer.getLogger().info("[Nameless AC] Disabled via bukkit.yml");
            return;
        }

        craftServer.getLogger().info("[Nameless AC] Enabled - built-in anti-cheat monitoring active");
        serverRef = craftServer;
        enabled = true;
        NamelessACListener listener = new NamelessACListener();
        Bukkit.getPluginManager().registerEvents(listener, new InternalNamelessPlugin(craftServer));
        // register /namelessac command
        try {
            org.bukkit.command.Command cmd = new NamelessACCommand();
            craftServer.getCommandMap().register("namelessac", cmd);
        } catch (Exception ex) {
            craftServer.getLogger().warning("[Nameless AC] Failed to register command: " + ex.getMessage());
        }
    }

    private static final class NamelessACListener implements Listener {
        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onPlayerInteract(PlayerInteractEvent event) {
            if (!enabled) return;

            if (event.getAction() == Action.LEFT_CLICK_AIR
                || event.getAction() == Action.LEFT_CLICK_BLOCK
                || event.getAction() == Action.RIGHT_CLICK_AIR
                || event.getAction() == Action.RIGHT_CLICK_BLOCK) {
                handlePlayerClick(event.getPlayer(), event.getAction().name());
            }
        }

        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onMove(PlayerMoveEvent event) {
            if (!enabled) return;

            Player player = event.getPlayer();
            if (player.hasPermission("namelessac.bypass") || player.isOp()) {
                return;
            }
            if (player.isFlying() || player.isGliding() || player.isInsideVehicle() || player.getAllowFlight()) {
                return;
            }
            if (event.getFrom().getWorld() == null || event.getTo() == null) {
                return;
            }
            if (event.getFrom().getWorld() != event.getTo().getWorld()) {
                return;
            }

            Location from = event.getFrom();
            Location to = event.getTo();
            double deltaX = to.getX() - from.getX();
            double deltaY = to.getY() - from.getY();
            double deltaZ = to.getZ() - from.getZ();
            double horizontalDistance = Math.sqrt((deltaX * deltaX) + (deltaZ * deltaZ));
            double verticalDistance = Math.abs(deltaY);

            if (horizontalDistance > MAX_HORIZONTAL_DISTANCE && verticalDistance < MAX_VERTICAL_DISTANCE) {
                int violations = VIOLATIONS.merge(player.getUniqueId(), 1, Integer::sum);
                if (violations >= 3) {
                    VIOLATIONS.remove(player.getUniqueId());
                    player.kickPlayer("[Nameless AC] detected suspicious movement");
                    player.sendMessage("§c[Nameless AC] blocked suspicious movement.");
                    event.setTo(from);
                } else {
                    player.sendMessage("§c[Nameless AC] warning: suspicious movement detected.");
                    event.setTo(from);
                }
            }
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onEntityDamage(org.bukkit.event.entity.EntityDamageByEntityEvent event) {
            if (!enabled) return;

            if (!(event.getDamager() instanceof Player)) return;
            Player player = (Player) event.getDamager();
            if (player.hasPermission("namelessac.bypass") || player.isOp()) return;

            // reach check
            Location eye = player.getEyeLocation();
            Location targetLoc = event.getEntity().getLocation();
            double reach = eye.distance(targetLoc);
            if (reach > MAX_REACH_DISTANCE) {
                int violations = VIOLATIONS.merge(player.getUniqueId(), 1, Integer::sum);
                player.sendMessage("§c[Nameless AC] warning: possible reach hack detected (" + String.format("%.2f", reach) + "m)");
                if (violations >= 3) {
                    VIOLATIONS.remove(player.getUniqueId());
                    player.kickPlayer("[Nameless AC] detected abnormal reach");
                }
            }

            // rapid attack check
            long now = System.currentTimeMillis();
            UUID id = player.getUniqueId();
            Long prev = LAST_ATTACK_TIMESTAMPS.put(id, now);
            if (prev != null) {
                long delta = now - prev;
                if (delta < ATTACK_WINDOW_MILLIS) {
                    VIOLATIONS.merge(id, 1, Integer::sum);
                    player.sendMessage("§c[Nameless AC] warning: rapid attacks detected (" + delta + "ms)");
                    if (VIOLATIONS.getOrDefault(id, 0) >= 3) {
                        VIOLATIONS.remove(id);
                        player.kickPlayer("[Nameless AC] detected rapid attacks");
                    }
                }
            }
        }
    }

    private static void handlePlayerClick(Player player, String action) {
        if (player == null || action == null || player.hasPermission("namelessac.bypass")) {
            return;
        }
    
        long now = System.currentTimeMillis();
        UUID playerId = player.getUniqueId();
        
        // Get the last valid click time without overwriting it instantly
        Long previousClick = LAST_CLICK_TIMESTAMPS.get(playerId);
    
        if (previousClick != null) {
            long delta = now - previousClick;
    
            if (delta < clickWindowMillis) {
                // Click is too fast! Track violation but DO NOT update the timestamp.
                // This prevents rapid packet spam from resetting their own cooldown.
                int currentViolations = VIOLATIONS.merge(playerId, 1, Integer::sum);
                
                // Only kick if they fail the check multiple times consecutively (e.g., 3+ violations)
                if (currentViolations >= 3) {
                    sendReport(player, action, delta);
                    LAST_CLICK_TIMESTAMPS.remove(playerId);
                    VIOLATIONS.remove(playerId); // Clear violations on kick
                    player.kickPlayer("§c[Nameless AC] Detected rapid clicks.");
                }
                return; // Exit early, ignoring this rapid click
            }
        }
        
        // If the click was at a normal speed, accept it and update the map
        LAST_CLICK_TIMESTAMPS.put(playerId, now);
    }


    private static void sendReport(Player player, String action, long delta) {
        if (!webhookEnabled || webhookUrl == null || webhookUrl.isBlank()) {
            return;
        }

        String payload = String.format(
            "{\"content\":\"[Nameless AC] report: player=%s action=%s deltaMs=%d world=%s x=%.2f y=%.2f z=%.2f\"}",
            player.getName(),
            action,
            delta,
            player.getWorld().getName(),
            player.getLocation().getX(),
            player.getLocation().getY(),
            player.getLocation().getZ()
        );

        CompletableFuture.runAsync(() -> {
            try {
                HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
                HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(webhookUrl))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();

                client.send(request, HttpResponse.BodyHandlers.ofString());
            } catch (Exception ignored) {
            }
        });
    }

    private static void sendWebhookTest(CommandSender sender) {
        if (!webhookEnabled || webhookUrl == null || webhookUrl.isBlank()) {
            return;
        }

        String invoker = sender instanceof Player ? ((Player) sender).getName() : "console";
        String payload = String.format(
            "{\"content\":\"[Nameless AC] webhook test from %s\"}",
            invoker
        );

        CompletableFuture.runAsync(() -> {
            try {
                HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
                HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(webhookUrl))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();

                client.send(request, HttpResponse.BodyHandlers.ofString());
            } catch (Exception ignored) {
            }
        });
    }

    // Simple command implementation for runtime control and inspection
    private static final class NamelessACCommand extends org.bukkit.command.Command {
        protected NamelessACCommand() {
            super("namelessac", "[Nameless AC] management command", "/namelessac <help>", java.util.List.of("ac", "nac"));
        }

        @Override
        public boolean execute(@NotNull org.bukkit.command.CommandSender sender, @NotNull String commandLabel, @NotNull String[] args) {
                if (args.length == 0) {
                sender.sendMessage("[Nameless AC] commands: help, status, enable, disable, webhook, clickwindow, violations");
                return true;
            }

            String sub = args[0].toLowerCase(java.util.Locale.ROOT);
            if (!"help".equals(sub)) {
                boolean isOp = sender.isOp();
                boolean hasManage = sender.hasPermission("namelessac.manage");
                boolean hasWebhookTest = sender.hasPermission("namelessac.webhook.test");
                if (!isOp && !hasManage && !("webhook".equals(sub) && args.length >= 2 && "test".equalsIgnoreCase(args[1]) && hasWebhookTest)) {
                    sender.sendMessage("You do not have permission to use /namelessac.");
                    return true;
                }
            }

            switch (sub) {
                case "help":
                    sender.sendMessage("/namelessac status - show enabled/webhook state");
                    sender.sendMessage("/namelessac enable|disable - toggle runtime monitoring");
                    sender.sendMessage("/namelessac webhook on|off|set <url>");
                    sender.sendMessage("/namelessac webhook test - send a test payload to the configured webhook");
                    sender.sendMessage("/namelessac clickwindow set <ms>");
                    sender.sendMessage("/namelessac violations [player]");
                    return true;
                case "status":
                    sender.sendMessage("enabled=" + enabled + " webhook=" + webhookEnabled + " url=" + (webhookUrl == null ? "" : webhookUrl));
                    return true;
                case "enable":
                    enabled = true;
                    sender.sendMessage("[Nameless AC] enabled (runtime)");
                    return true;
                case "disable":
                    enabled = false;
                    sender.sendMessage("[Nameless AC] disabled (runtime)");
                    return true;
                case "webhook":
                    if (args.length < 2) {
                        sender.sendMessage("Usage: webhook on|off|set <url>|test");
                        return true;
                    }
                    if ("test".equalsIgnoreCase(args[1])) {
                        if (!sender.isOp() && !sender.hasPermission("namelessac.webhook.test")) {
                            sender.sendMessage("You do not have permission to test the webhook.");
                            return true;
                        }
                        if (!webhookEnabled || webhookUrl == null || webhookUrl.isBlank()) {
                            sender.sendMessage("Webhook is not configured or enabled.");
                            return true;
                        }
                        sendWebhookTest(sender);
                        sender.sendMessage("Webhook test payload queued to " + webhookUrl);
                        return true;
                    }
                    if ("on".equalsIgnoreCase(args[1])) {
                        webhookEnabled = true;
                        sender.sendMessage("Webhook enabled");
                        return true;
                    } else if ("off".equalsIgnoreCase(args[1])) {
                        webhookEnabled = false;
                        sender.sendMessage("Webhook disabled");
                        return true;
                    } else if ("set".equalsIgnoreCase(args[1]) && args.length >= 3) {
                        webhookUrl = args[2];
                        sender.sendMessage("Webhook URL set");
                        return true;
                    }
                    sender.sendMessage("Invalid webhook subcommand");
                    return true;
                case "clickwindow":
                    if (args.length >= 3 && "set".equalsIgnoreCase(args[1])) {
                        try {
                            clickWindowMillis = Long.parseLong(args[2]);
                            sender.sendMessage("click window set to " + clickWindowMillis + "ms");
                        } catch (NumberFormatException ex) {
                            sender.sendMessage("Invalid number");
                        }
                        return true;
                    }
                    sender.sendMessage("Usage: clickwindow set <ms>");
                    return true;
                case "violations": {
                    if (args.length >= 2) {
                        String name = args[1];
                        org.bukkit.OfflinePlayer p = Bukkit.getOfflinePlayer(name);
                        int v = VIOLATIONS.getOrDefault(p.getUniqueId(), 0);
                        sender.sendMessage(name + " violations=" + v);
                        return true;
                    } else {
                        sender.sendMessage("Current violation counts:");
                        for (java.util.Map.Entry<UUID, Integer> e : VIOLATIONS.entrySet()) {
                            sender.sendMessage(e.getKey() + " = " + e.getValue());
                        }
                        return true;
                    }
                }
                default:
                    sender.sendMessage("Unknown subcommand. Use /namelessac help");
                    return true;
            }
        }

        @NotNull
        @Override
        public java.util.List<String> tabComplete(@NotNull org.bukkit.command.CommandSender sender, @NotNull String alias, @NotNull String[] args) {
            if (args.length == 1) {
                return java.util.List.of("help","status","enable","disable","webhook","clickwindow","violations");
            }
            return java.util.List.of();
        }
    }

    private static final class InternalNamelessPlugin extends PluginBase {
        private final org.bukkit.craftbukkit.CraftServer server;

        private final LifecycleEventManager<org.bukkit.plugin.Plugin> lifecycleManager = new LifecycleEventManager<org.bukkit.plugin.Plugin>() {
            @Override
            public void registerEventHandler(@NotNull LifecycleEventHandlerConfiguration<? super org.bukkit.plugin.Plugin> handlerConfiguration) {
                // No-op; built-in [Nameless AC] does not support lifecycle events.
            }
        };

        private InternalNamelessPlugin(org.bukkit.craftbukkit.CraftServer server) {
            this.server = server;
        }

        @Override
        public @NotNull LifecycleEventManager<org.bukkit.plugin.Plugin> getLifecycleManager() {
            return this.lifecycleManager;
        }

        @Override
        public @NotNull PluginMeta getPluginMeta() {
            return new PluginMeta() {
                @Override
                public String getName() {
                    return "NamelessAC";
                }

                @Override
                public String getMainClass() {
                    return NamelessAC.class.getName();
                }

                @Override
                public PluginLoadOrder getLoadOrder() {
                    return PluginLoadOrder.POSTWORLD;
                }

                @Override
                public String getVersion() {
                    return "1.0.0";
                }

                @Override
                public String getLoggerPrefix() {
                    return null;
                }

                @Override
                public java.util.List<String> getPluginDependencies() {
                    return java.util.List.of();
                }

                @Override
                public java.util.List<String> getPluginSoftDependencies() {
                    return java.util.List.of();
                }

                @Override
                public java.util.List<String> getLoadBeforePlugins() {
                    return java.util.List.of();
                }

                @Override
                public java.util.List<String> getProvidedPlugins() {
                    return java.util.List.of();
                }

                @Override
                public java.util.List<String> getAuthors() {
                    return java.util.List.of("NamelessAC");
                }

                @Override
                public java.util.List<String> getContributors() {
                    return java.util.List.of();
                }

                @Override
                public String getDescription() {
                    return "Built-in [Nameless AC] internal plugin";
                }

                @Override
                public String getWebsite() {
                    return null;
                }

                @Override
                public java.util.List<org.bukkit.permissions.Permission> getPermissions() {
                    return java.util.List.of(
                        new Permission("namelessac.manage", "Allows managing [Nameless AC] runtime settings", PermissionDefault.OP),
                        new Permission("namelessac.webhook.test", "Allows sending a [Nameless AC] webhook test", PermissionDefault.OP)
                    );
                }

                @Override
                public org.bukkit.permissions.PermissionDefault getPermissionDefault() {
                    return org.bukkit.permissions.PermissionDefault.OP;
                }

                @Override
                public @Nullable String getAPIVersion() {
                    return null;
                }
            };
        }

        @Override
        public @NotNull PluginDescriptionFile getDescription() {
            try {
                return new PluginDescriptionFile(new java.io.StringReader(
                    "name: NamelessAC\n" +
                    "main: org.bukkit.craftbukkit.nameless.NamelessAC\n" +
                    "version: 1.0.0\n" +
                    "api-version: 1.20\n"
                ));
            } catch (org.bukkit.plugin.InvalidDescriptionException ex) {
                throw new IllegalStateException("Failed to build built-in NamelessAC plugin description", ex);
            }
        }

        @Override
        public @NotNull java.io.File getDataFolder() {
            return this.server.getWorldContainer();
        }

        @Override
        public boolean onCommand(@NotNull org.bukkit.command.CommandSender sender, @NotNull org.bukkit.command.Command command, @NotNull String label, @NotNull String @NotNull [] args) {
            return false;
        }

        @Override
        public @Nullable java.util.List<String> onTabComplete(@NotNull org.bukkit.command.CommandSender sender, @NotNull org.bukkit.command.Command command, @NotNull String label, @NotNull String @NotNull [] args) {
            return null;
        }

        @Override
        public @NotNull org.bukkit.configuration.file.FileConfiguration getConfig() {
            throw new UnsupportedOperationException("[Nameless AC] does not use a config");
        }

        @Override
        public @Nullable java.io.InputStream getResource(@NotNull String filename) {
            return null;
        }

        @Override
        public void saveConfig() {
        }

        @Override
        public void saveDefaultConfig() {
        }

        @Override
        public void saveResource(@NotNull String resourcePath, boolean replace) {
        }

        @Override
        public void reloadConfig() {
        }

        @Override
        public @NotNull org.bukkit.plugin.PluginLoader getPluginLoader() {
            throw new UnsupportedOperationException("[Nameless AC] does not have a PluginLoader");
        }

        @Override
        public @NotNull Logger getLogger() {
            return this.server.getLogger();
        }

        @Override
        public @NotNull org.bukkit.Server getServer() {
            return this.server;
        }

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public void onDisable() {
        }

        @Override
        public void onLoad() {
        }

        @Override
        public void onEnable() {
        }

        @Override
        public boolean isNaggable() {
            return false;
        }

        @Override
        public void setNaggable(boolean canNag) {
        }

        @Override
        public @Nullable org.bukkit.generator.ChunkGenerator getDefaultWorldGenerator(@NotNull String worldName, @Nullable String id) {
            return null;
        }

        @Override
        public @Nullable org.bukkit.generator.BiomeProvider getDefaultBiomeProvider(@NotNull String worldName, @Nullable String id) {
            return null;
        }
    }
}
