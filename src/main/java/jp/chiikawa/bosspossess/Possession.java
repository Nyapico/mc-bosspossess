package jp.chiikawa.bosspossess;

import io.lumine.mythic.core.mobs.ActiveMob;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

final class Possession {
    final Player player;
    final Settings.Boss definition;
    final ActiveMob mob;
    final Entity boss;
    final double[] readyAt;
    // Keep detached mounts too, so dismount skills cannot leave control mobs behind.
    final Map<UUID, Entity> mounts = new LinkedHashMap<>();
    final boolean invulnerable;
    final boolean collidable;
    final boolean silent;
    final boolean invisible;
    final PotionEffect invisibility;
    final int startTick;
    UUID lastRoot;
    Location lastPlaced;

    Possession(Player player, Settings.Boss definition, ActiveMob mob) {
        this.player = player;
        this.definition = definition;
        this.mob = mob;
        this.boss = mob.getEntity().getBukkitEntity();
        this.readyAt = new double[definition.skills().size()];
        Arrays.fill(readyAt, Double.NEGATIVE_INFINITY);
        invulnerable = player.isInvulnerable();
        collidable = player.isCollidable();
        silent = player.isSilent();
        invisible = player.isInvisible();
        invisibility = player.getPotionEffect(PotionEffectType.INVISIBILITY);
        startTick = Bukkit.getCurrentTick();
        Entity root = root();
        rememberPosition(root);
    }

    Entity root() {
        Entity root = boss;
        while (root.getVehicle() != null) {
            root = root.getVehicle();
            mounts.put(root.getUniqueId(), root);
        }
        return root;
    }

    void rememberPosition(Entity root) {
        lastRoot = root.getUniqueId();
        lastPlaced = root.getLocation().clone();
    }

    boolean owns(Entity entity) {
        if (entity == null) return false;
        // Refresh in case a skill mounted a new entity since the preceding tick.
        root();
        return boss.getUniqueId().equals(entity.getUniqueId()) || mounts.containsKey(entity.getUniqueId());
    }

    void restorePlayer() {
        player.removePotionEffect(PotionEffectType.INVISIBILITY);
        boolean effectRemaining = false;
        if (invisibility != null) {
            int elapsed = Math.max(0, Bukkit.getCurrentTick() - startTick);
            if (invisibility.isInfinite()) {
                player.addPotionEffect(invisibility);
                effectRemaining = true;
            } else if (invisibility.getDuration() > elapsed) {
                player.addPotionEffect(invisibility.withDuration(invisibility.getDuration() - elapsed));
                effectRemaining = true;
            }
        }
        // A potion that expired during possession must not leave permanent invisibility.
        player.setInvisible(invisible && (invisibility == null || effectRemaining));
        player.setInvulnerable(invulnerable);
        player.setCollidable(collidable);
        player.setSilent(silent);
    }

    static double now() {
        return System.nanoTime() / 1_000_000_000.0;
    }

    double left(int index, double now) {
        return Math.max(0, readyAt[index] - now);
    }

    String state(double now) {
        StringBuilder json = new StringBuilder("{\"active\":true,\"boss\":").append(quote(definition.name()))
                .append(",\"skills\":[");
        for (int i = 0; i < readyAt.length; i++) {
            if (i > 0) json.append(',');
            Settings.Skill skill = definition.skills().get(i);
            json.append("{\"name\":").append(quote(skill.name())).append(",\"cd\":")
                    .append(skill.cooldown()).append(",\"left\":").append(left(i, now))
                    .append(",\"group\":").append(quote(skill.group())).append('}');
        }
        return json.append("]}").toString();
    }

    static String quote(String text) {
        StringBuilder json = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                case '\b' -> json.append("\\b");
                case '\f' -> json.append("\\f");
                case '\n' -> json.append("\\n");
                case '\r' -> json.append("\\r");
                case '\t' -> json.append("\\t");
                default -> {
                    if (c < 0x20) json.append(String.format("\\u%04x", (int) c));
                    else json.append(c);
                }
            }
        }
        return json.append('"').toString();
    }
}
