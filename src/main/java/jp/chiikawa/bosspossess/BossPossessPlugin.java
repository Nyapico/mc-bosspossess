package jp.chiikawa.bosspossess;

import io.lumine.mythic.bukkit.BukkitAdapter;
import io.lumine.mythic.bukkit.MythicBukkit;
import io.lumine.mythic.core.mobs.ActiveMob;
import io.papermc.paper.entity.TeleportFlag;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.RayTraceResult;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;

public final class BossPossessPlugin extends JavaPlugin implements Listener, PluginMessageListener {
    static final String SKILL_CHANNEL = "bosspossess:skill";
    static final String STATE_CHANNEL = "bosspossess:state";
    private static final String PERMISSION = "bosspossess.use";
    private final Map<UUID, Possession> sessions = new HashMap<>();
    private Settings settings;
    private BukkitTask ticker;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        try {
            settings = Settings.load(new File(getDataFolder(), "config.yml"));
        } catch (Exception exception) {
            getLogger().log(Level.SEVERE, "config.yml を読み込めません", exception);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        for (String name : List.of("possess", "unpossess", "bosspossess")) {
            Objects.requireNonNull(getCommand(name)).setExecutor(this);
            Objects.requireNonNull(getCommand(name)).setTabCompleter(this);
        }
        getServer().getMessenger().registerIncomingPluginChannel(this, SKILL_CHANNEL, this);
        getServer().getMessenger().registerOutgoingPluginChannel(this, STATE_CHANNEL);
        getServer().getPluginManager().registerEvents(this, this);
        ticker = getServer().getScheduler().runTaskTimer(this, this::tick, 1L, 1L);
    }

    @Override
    public void onDisable() {
        if (ticker != null) ticker.cancel();
        for (Possession session : new ArrayList<>(sessions.values())) {
            release(session, "プラグイン停止", true);
        }
        getServer().getMessenger().unregisterIncomingPluginChannel(this);
        getServer().getMessenger().unregisterOutgoingPluginChannel(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            sender.sendMessage("権限がありません。");
            return true;
        }
        switch (command.getName().toLowerCase(Locale.ROOT)) {
            case "bosspossess" -> {
                if (args.length != 1 || !args[0].equalsIgnoreCase("reload")) return false;
                try {
                    Settings updated = Settings.load(new File(getDataFolder(), "config.yml"));
                    settings = updated;
                    sender.sendMessage("BossPossess の設定を再読み込みしました。ボス定義は次の乗り移りから適用されます。");
                } catch (Exception exception) {
                    sender.sendMessage("設定の読み込みに失敗しました。現在の設定を維持します。ログを確認してください。");
                    getLogger().log(Level.WARNING, "config.yml の再読み込み失敗", exception);
                }
            }
            case "possess" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("プレイヤーから実行してください。");
                    return true;
                }
                if (args.length != 1) return false;
                Settings.Boss definition = settings.bosses().get(args[0].toLowerCase(Locale.ROOT));
                if (definition == null) {
                    sender.sendMessage("ボス: " + String.join(", ", settings.bosses().keySet()));
                    return true;
                }
                possess(player, definition);
            }
            case "unpossess" -> {
                if (args.length != 0) return false;
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("プレイヤーから実行してください。");
                    return true;
                }
                Possession session = sessions.get(player.getUniqueId());
                if (session == null) player.sendMessage("乗り移り中ではありません。");
                else release(session, "コマンド", true);
            }
            default -> { return false; }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission(PERMISSION) || args.length != 1) return List.of();
        List<String> options = switch (command.getName().toLowerCase(Locale.ROOT)) {
            case "possess" -> new ArrayList<>(settings.bosses().keySet());
            case "bosspossess" -> List.of("reload");
            default -> List.of();
        };
        String prefix = args[0].toLowerCase(Locale.ROOT);
        return options.stream().filter(option -> option.startsWith(prefix)).toList();
    }

    private void possess(Player player, Settings.Boss definition) {
        Possession old = sessions.get(player.getUniqueId());
        if (old != null) release(old, "乗り換え", true);
        if (player.isDead() || player.isInsideVehicle()) {
            player.sendMessage("生存中かつ乗り物から降りた状態で実行してください。");
            return;
        }
        ActiveMob mob = null;
        Possession session = null;
        try {
            if (MythicBukkit.inst().getMobManager().getMythicMob(definition.mob()).isEmpty()) {
                player.sendMessage("MythicMobs の操作用 mob がありません: " + definition.mob());
                return;
            }
            mob = MythicBukkit.inst().getMobManager().spawnMob(definition.mob(), player.getLocation());
            if (mob == null || mob.getEntity() == null) throw new IllegalStateException("mob を生成できませんでした");
            session = new Possession(player, definition, mob);
            sessions.put(player.getUniqueId(), session);
            if (!session.boss.isValid() || session.boss.isDead()) throw new IllegalStateException("生成したボスが無効です");
            for (Player viewer : Bukkit.getOnlinePlayers()) {
                if (!viewer.equals(player)) viewer.hidePlayer(this, player);
            }
            player.removePotionEffect(PotionEffectType.INVISIBILITY);
            player.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY,
                    PotionEffect.INFINITE_DURATION, 0, false, false, false));
            player.setInvisible(true);
            player.setInvulnerable(true);
            player.setCollidable(false);
            player.setSilent(true);
            sendState(session);
            player.sendMessage(definition.name() + " に乗り移りました。/unpossess で解除できます。");
            getLogger().info("乗り移り player=" + player.getName() + " boss=" + definition.key() + " entity=" + session.boss.getUniqueId());
        } catch (Exception exception) {
            if (session != null) release(session, "生成失敗", true);
            else if (mob != null) mob.remove();
            player.sendMessage("ボスへの乗り移りに失敗しました。ログを確認してください。");
            getLogger().log(Level.WARNING, "乗り移り失敗 player=" + player.getName() + " mob=" + definition.mob(), exception);
        }
    }

    private void tick() {
        for (Possession session : new ArrayList<>(sessions.values())) {
            try {
                if (sessions.get(session.player.getUniqueId()) != session) continue;
                if (!valid(session)) {
                    release(session, "ボス無効・死亡・ワールド変更・退出", true);
                    continue;
                }
                Entity root = session.root();
                if (!root.isValid() || root.isDead() || !root.getWorld().equals(session.player.getWorld())) {
                    release(session, "乗り物無効・ワールド変更", true);
                    continue;
                }
                Location position = root.getLocation();
                Location desired = session.player.getLocation();
                boolean sameRoot = root.getUniqueId().equals(session.lastRoot);
                if (sameRoot && position.getWorld().equals(session.lastPlaced.getWorld())
                        && position.distance(session.lastPlaced) > settings.followMaxGap()) {
                    // Only position follows a skill; retain the controller's current view direction.
                    position.setYaw(desired.getYaw());
                    position.setPitch(desired.getPitch());
                    if (!session.player.teleport(position)) {
                        release(session, "プレイヤー追従失敗", true);
                        continue;
                    }
                } else if (!root.teleport(desired, TeleportFlag.EntityState.RETAIN_PASSENGERS)) {
                    release(session, "ボス追従失敗", true);
                    continue;
                }
                Location view = session.player.getLocation();
                rotate(root, view);
                if (!root.equals(session.boss)) rotate(session.boss, view);
                session.rememberPosition(root);
            } catch (Exception exception) {
                getLogger().log(Level.WARNING, "追従失敗 player=" + session.player.getName(), exception);
                release(session, "追従エラー", true);
            }
        }
    }

    private boolean valid(Possession session) {
        return session.player.isOnline() && !session.player.isDead() && !session.mob.isDead()
                && session.boss.isValid() && !session.boss.isDead()
                && session.boss.getWorld().equals(session.player.getWorld());
    }

    private void rotate(Entity entity, Location view) {
        entity.setRotation(view.getYaw(), view.getPitch());
        if (entity instanceof LivingEntity living) living.setBodyYaw(view.getYaw());
        if (entity instanceof Mob mob) {
            // Paper look control updates head yaw/pitch as well as the entity rotation.
            mob.lookAt(mob.getEyeLocation().add(view.getDirection().multiply(32)), 360, 360);
        }
    }

    private void release(Possession session, String reason, boolean removeLiving) {
        if (!sessions.remove(session.player.getUniqueId(), session)) return;
        try {
            // Death belongs to HalloweenLoot. Never remove the dying boss or its mounts here.
            if (removeLiving && !session.boss.isDead() && !session.mob.isDead()) {
                session.root();
                session.mob.remove();
                for (Entity mount : session.mounts.values()) {
                    if (!mount.isDead() && mount.isValid() && !(mount instanceof Player)) {
                        ActiveMob active = MythicBukkit.inst().getMobManager().getActiveMob(mount.getUniqueId()).orElse(null);
                        if (active != null) active.remove();
                        else mount.remove();
                    }
                }
            }
        } catch (Exception exception) {
            getLogger().log(Level.WARNING, "操作用ボスの削除失敗", exception);
        } finally {
            session.restorePlayer();
            for (Player viewer : Bukkit.getOnlinePlayers()) {
                if (!viewer.equals(session.player)) viewer.showPlayer(this, session.player);
            }
            sendJson(session.player, "{\"active\":false}");
            getLogger().info("解除 player=" + session.player.getName() + " boss=" + session.definition.key() + " reason=" + reason);
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!channel.equals(SKILL_CHANNEL) || message.length != 1) return;
        Possession session = sessions.get(player.getUniqueId());
        if (session == null) return;
        int index = Byte.toUnsignedInt(message[0]) - 1;
        if (index < 0 || index >= session.readyAt.length) return;
        if (!valid(session)) {
            release(session, "スキル時ボス無効", true);
            return;
        }
        if (session.left(index, Possession.now()) > 0) {
            sendState(session);
            return;
        }
        try {
            Player target = findTarget(session);
            if (target != null) {
                if (session.boss instanceof Mob mob) mob.setTarget(target);
                session.mob.setTarget(BukkitAdapter.adapt(target));
            }
            // Set first: a synchronous signal may re-enter plugin code.
            session.readyAt[index] = Possession.now() + session.definition.skills().get(index).cooldown();
            session.mob.signalMob(BukkitAdapter.adapt(player), "HWC_" + (index + 1));
            getLogger().info("スキル player=" + player.getName() + " boss=" + session.definition.key() + " signal=HWC_" + (index + 1));
        } catch (Exception exception) {
            session.readyAt[index] = Double.NEGATIVE_INFINITY;
            getLogger().log(Level.WARNING, "スキル実行失敗 player=" + player.getName(), exception);
        }
        if (sessions.get(player.getUniqueId()) == session) sendState(session);
    }

    private Player findTarget(Possession session) {
        Player controller = session.player;
        Location eye = controller.getEyeLocation();
        RayTraceResult ray = controller.getWorld().rayTrace(eye, eye.getDirection(), settings.lookRange(),
                FluidCollisionMode.NEVER, true, 0, entity -> entity instanceof Player candidate && eligible(controller, candidate));
        if (ray != null && ray.getHitEntity() instanceof Player target) return target;
        Player nearest = null;
        double distance = 32 * 32;
        Location origin = session.boss.getLocation();
        for (Player candidate : session.boss.getWorld().getPlayers()) {
            if (!eligible(controller, candidate)) continue;
            double current = candidate.getLocation().distanceSquared(origin);
            if (current <= distance) {
                distance = current;
                nearest = candidate;
            }
        }
        return nearest;
    }

    private boolean eligible(Player controller, Player candidate) {
        return !candidate.equals(controller) && candidate.isOnline() && !candidate.isDead()
                && controller.canSee(candidate) && !candidate.isInvisible()
                && !candidate.hasPotionEffect(PotionEffectType.INVISIBILITY)
                && !sessions.containsKey(candidate.getUniqueId())
                && candidate.getGameMode() != GameMode.SPECTATOR && candidate.getGameMode() != GameMode.CREATIVE;
    }

    private void sendState(Possession session) {
        sendJson(session.player, session.state(Possession.now()));
    }

    private void sendJson(Player player, String json) {
        if (isEnabled() && player.isOnline()) player.sendPluginMessage(this, STATE_CHANNEL, json.getBytes(StandardCharsets.UTF_8));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginDisable(PluginDisableEvent event) {
        if (event.getPlugin() != this) return;
        // Paper fires this before setEnabled(false); plugin messaging is still permitted here.
        // onDisable also restores any remaining sessions if shutdown bypassed the event.
        for (Possession session : new ArrayList<>(sessions.values())) release(session, "プラグイン停止", true);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        for (Possession session : sessions.values()) {
            if (!event.getPlayer().equals(session.player)) event.getPlayer().hidePlayer(this, session.player);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Possession session = sessions.get(event.getPlayer().getUniqueId());
        if (session != null) release(session, "退出", true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        for (Possession session : new ArrayList<>(sessions.values())) {
            if (session.boss.getUniqueId().equals(event.getEntity().getUniqueId())) release(session, "ボス死亡", false);
        }
    }

    // 乗り移り中の右クリックは MOD が技の発動に使うので、斧の皮はぎ・置く・使うなどをさせない（0.2.0）
    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent event) {
        if (!sessions.containsKey(event.getPlayer().getUniqueId())) return;
        if (event.getAction() == Action.RIGHT_CLICK_AIR || event.getAction() == Action.RIGHT_CLICK_BLOCK) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (sessions.containsKey(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        // Entity damage from skills may name the trigger, a projectile, or the boss as source.
        if (event.getEntity() instanceof Player player && sessions.containsKey(player.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        Entity attacker = event.getDamageSource().getCausingEntity();
        if (attacker == null) attacker = event.getDamager();
        if (attacker instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) attacker = shooter;
        if (attacker instanceof Player player) {
            Possession session = sessions.get(player.getUniqueId());
            if (session != null && session.owns(event.getEntity())) event.setCancelled(true);
        }
    }
}
