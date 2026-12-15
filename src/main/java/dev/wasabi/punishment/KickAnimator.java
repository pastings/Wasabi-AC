package dev.wasabi.punishment;

import dev.wasabi.Wasabi;
import dev.wasabi.config.WasabiConfig;
import dev.wasabi.packet.NMS;
import dev.wasabi.util.Text;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.lang.reflect.Constructor;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The kick animation: a brief screen flash made of title packets (a band of solid blocks cycling through the
 * configured colours), then the sound and the "KICKED" title, followed by the disconnect after the configured
 * duration. Uses scheduled tasks only (never blocks the main thread), prevents duplicate animations, cleans up
 * if the player leaves mid-animation, and skips the animation for {@code wasabi.bypass.animation} holders and for
 * emergency (security) kicks. Main thread only.
 */
public final class KickAnimator {

    /** Full-block band used for the title-packet screen flash. */
    private static final String FLASH_BAR = "\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588\u2588";

    private final Wasabi plugin;
    private final Map<UUID, BukkitTask> animating = new ConcurrentHashMap<UUID, BukkitTask>();
    private Constructor<?> titleTimesCtor;
    private Object titleTimesAction;
    private boolean titleReflectionFailed;

    public KickAnimator(Wasabi plugin) {
        this.plugin = plugin;
    }

    public boolean isAnimating(UUID uuid) {
        return animating.containsKey(uuid);
    }

    /**
     * Kicks a player, with the animation unless {@code immediate} is true, the animation is disabled, or the player
     * has {@code wasabi.bypass.animation}.
     *
     * @return false if the player is already being kicked
     */
    public boolean kick(final Player p, String reason, boolean immediate) {
        if (p == null || !p.isOnline()) return false;
        if (animating.containsKey(p.getUniqueId())) return false;
        final WasabiConfig c = plugin.getConfiguration();
        final String message = Text.color(c.str("kick-animation.kick-message", "&2You have been kicked.\n&fReason: &f%reason%")
                .replace("%reason%", reason).replace("%player%", p.getName()));
        if (immediate || !c.bool("kick-animation.enabled", true) || p.hasPermission("wasabi.bypass.animation")) {
            p.kickPlayer(message);
            return true;
        }
        final int duration = Math.max(0, c.integer("kick-animation.duration", 20));
        String effects = c.str("kick-animation.screen-effect", "FLASH").toUpperCase(java.util.Locale.ROOT);
        final boolean flash = effects.contains("FLASH");
        final int flashTicks = flash ? Math.max(1, Math.min(40, c.integer("kick-animation.flash-ticks", 6))) : 0;
        int effectTicks = duration + flashTicks + 20;
        if (effects.contains("BLINDNESS") || effects.contains("BOTH")) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, effectTicks, 1, false, false), true);
        }
        if (effects.contains("NAUSEA") || effects.contains("CONFUSION") || effects.contains("BOTH")) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.CONFUSION, effectTicks, 1, false, false), true);
        }
        List<String> colors = c.list("kick-animation.flash-colors");
        if (colors.isEmpty()) colors = Arrays.asList("&a", "&2", "&f");
        final List<String> flashColors = colors;
        final Sound sound = WasabiConfig.resolveSound(c.str("kick-animation.sound", "BLAZE_DEATH"));
        final float volume = (float) c.num("kick-animation.volume", 1.0), pitch = (float) c.num("kick-animation.pitch", 1.0);
        final int fadeIn = c.integer("kick-animation.fade-in", 5);
        final int stay = Math.max(duration, c.integer("kick-animation.stay", duration));
        final int fadeOut = c.integer("kick-animation.fade-out", 5);
        final String title = Text.color(c.str("kick-animation.title", "&2&lKICKED").replace("%reason%", reason));
        final String subtitle = Text.color(c.str("kick-animation.subtitle", "&a%reason%").replace("%reason%", reason));
        final UUID id = p.getUniqueId();
        // One task drives the whole sequence: flash frames, then sound + KICKED title, then the disconnect.
        BukkitTask task = plugin.getServer().getScheduler().runTaskTimer(plugin, new Runnable() {
            private int tick;

            @Override
            public void run() {
                Player online = plugin.getServer().getPlayer(id);
                if (online == null || !online.isOnline()) {
                    BukkitTask t = animating.remove(id);
                    if (t != null) t.cancel();
                    return;
                }
                if (tick < flashTicks) {
                    // Screen flash: a solid band of full blocks as title and subtitle, cycling through the colours.
                    String color = Text.color(flashColors.get(tick % flashColors.size()));
                    sendTimes(online, 0, 3, 2);
                    online.sendTitle(color + FLASH_BAR, color + FLASH_BAR);
                } else if (tick == flashTicks) {
                    if (sound != null) online.playSound(online.getLocation(), sound, volume, pitch);
                    sendTimes(online, flash ? 0 : fadeIn, stay, fadeOut);
                    online.sendTitle(title, subtitle);
                } else if (tick >= flashTicks + duration) {
                    BukkitTask t = animating.remove(id);
                    if (t != null) t.cancel();
                    online.resetTitle();
                    online.kickPlayer(message);
                    return;
                }
                tick++;
            }
        }, 0L, 1L);
        animating.put(id, task);
        return true;
    }

    /** Called when a player disconnects: cancels a running animation (the kick goal is already achieved). */
    public void onQuit(UUID uuid) {
        BukkitTask t = animating.remove(uuid);
        if (t != null) t.cancel();
    }

    /** Finishes every running animation immediately (plugin disable). */
    public void finishAll() {
        for (Map.Entry<UUID, BukkitTask> e : animating.entrySet()) {
            e.getValue().cancel();
            Player p = plugin.getServer().getPlayer(e.getKey());
            if (p != null) p.kickPlayer(Text.color(plugin.getConfiguration().str("kick-animation.kick-message", "&2Kicked").replace("%reason%", "Kicked")));
        }
        animating.clear();
    }

    /** Sends the title TIMES packet so fade timings match the animation duration (1.8 API has no timing method). */
    private void sendTimes(Player p, int fadeIn, int stay, int fadeOut) {
        if (titleReflectionFailed) return;
        try {
            if (titleTimesCtor == null) {
                Class<?> packet = NMS.nms("PacketPlayOutTitle");
                Class<?> action = NMS.nms("PacketPlayOutTitle$EnumTitleAction");
                Class<?> component = NMS.nms("IChatBaseComponent");
                titleTimesCtor = packet.getConstructor(action, component, int.class, int.class, int.class);
                for (Object constant : action.getEnumConstants()) {
                    if (((Enum<?>) constant).name().equals("TIMES")) titleTimesAction = constant;
                }
            }
            NMS.sendPacket(p, titleTimesCtor.newInstance(titleTimesAction, null, fadeIn, stay, fadeOut));
        } catch (ReflectiveOperationException e) {
            titleReflectionFailed = true;
            plugin.getLog().error("Title timing packet unavailable; titles use client default timings", e);
        }
    }
}
