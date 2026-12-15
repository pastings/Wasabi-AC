package dev.wasabi.checks.world;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.EventCheck;
import dev.wasabi.detection.MoveCheck;
import dev.wasabi.detection.PacketCheck;
import dev.wasabi.packet.PacketType;
import dev.wasabi.packet.WrappedPacket;
import dev.wasabi.player.PlayerData;
import dev.wasabi.prediction.MoveResult;
import dev.wasabi.prediction.WorldTracker;
import dev.wasabi.util.MathUtil;
import dev.wasabi.util.Text;
import org.bukkit.GameMode;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * Mining faster than the 1.8.9 client can. The packet thread records, for the current dig, how many client ticks
 * were spent on the ground / in the air / under water (the client applies its own per-tick state). When the server
 * accepts the break, the exact held item and potion effects are read on the main thread and the vanilla damage
 * per tick is summed over those ticks. The total must reach 1.0.
 */
public final class FastBreakCheck extends Check implements PacketCheck, MoveCheck, EventCheck {

    private static final class State {
        boolean active;
        int x, y, z, slot;
        // [ground][water]
        final int[] ticks = new int[4];
        // completed dig, waiting for the BlockBreakEvent
        boolean done;
        int dx, dy, dz;
        final int[] doneTicks = new int[4];
    }

    public FastBreakCheck() {
        super("FastBreak", CheckCategory.WORLD, "Breaking blocks faster than possible", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onPacket(PlayerData d, WrappedPacket p) {
        if (p.type == PacketType.HELD_ITEM_SLOT) {
            ((State) state(d)).active = false; // changing the tool restarts the dig client-side
            return;
        }
        if (p.type != PacketType.BLOCK_DIG) return;
        State s = state(d);
        if ("START_DESTROY_BLOCK".equals(p.action)) {
            s.active = true;
            s.x = p.blockX;
            s.y = p.blockY;
            s.z = p.blockZ;
            s.slot = d.heldSlot;
            for (int i = 0; i < 4; i++) s.ticks[i] = 0;
            addTick(d, s, d.clientGround);
        } else if ("ABORT_DESTROY_BLOCK".equals(p.action)) {
            s.active = false;
        } else if ("STOP_DESTROY_BLOCK".equals(p.action)) {
            if (s.active && s.x == p.blockX && s.y == p.blockY && s.z == p.blockZ && s.slot == d.heldSlot) {
                s.done = true;
                s.dx = s.x;
                s.dy = s.y;
                s.dz = s.z;
                System.arraycopy(s.ticks, 0, s.doneTicks, 0, 4);
            } else {
                s.done = false;
            }
            s.active = false;
        }
    }

    @Override
    public void onMove(PlayerData d, MoveResult r) {
        State s = state(d);
        if (s.active) addTick(d, s, r.clientGround);
    }

    private void addTick(PlayerData d, State s, boolean ground) {
        boolean water = false;
        WorldTracker.WorldView view = plugin.getWorldTracker().view(d.worldName);
        if (view.isValid()) {
            int ex = MathUtil.floor(d.x), ey = MathUtil.floor(d.y + d.eyeHeight()), ez = MathUtil.floor(d.z);
            int a = view.getId(ex, ey, ez), b = view.getId(ex, ey + 1, ez);
            water = (a == 8 || a == 9) && (b == 8 || b == 9); // only when certainly submerged (favours the player)
        }
        s.ticks[(ground ? 0 : 2) + (water ? 1 : 0)]++;
    }

    @Override
    public void onBlockBreak(PlayerData d, BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (p.getGameMode() == GameMode.CREATIVE) return;
        Block block = e.getBlock();
        int[] ticks = new int[4];
        synchronized (d) {
            State s = state(d);
            if (!s.done || s.dx != block.getX() || s.dy != block.getY() || s.dz != block.getZ()) return;
            s.done = false;
            System.arraycopy(s.doneTicks, 0, ticks, 0, 4);
        }
        @SuppressWarnings("deprecation")
        int id = block.getTypeId();
        ItemStack hand = p.getItemInHand();
        @SuppressWarnings("deprecation")
        int item = hand == null ? 0 : hand.getTypeId();
        int efficiency = hand == null ? 0 : hand.getEnchantmentLevel(Enchantment.DIG_SPEED);
        int haste = -1, fatigue = -1;
        for (PotionEffect pe : p.getActivePotionEffects()) {
            if (pe.getType().equals(PotionEffectType.FAST_DIGGING)) haste = pe.getAmplifier();
            else if (pe.getType().equals(PotionEffectType.SLOW_DIGGING)) fatigue = pe.getAmplifier();
        }
        ItemStack helmet = p.getInventory().getHelmet();
        boolean aqua = helmet != null && helmet.getEnchantmentLevel(Enchantment.WATER_WORKER) > 0;
        // potion effects reach the client one round trip late: use the more favourable of current / previous
        haste = Math.max(haste, d.hasteAmp);
        if (System.currentTimeMillis() - d.potionChange < d.ping() + 1000) fatigue = -1;
        double progress = 0;
        for (int i = 0; i < 4; i++) {
            if (ticks[i] == 0) continue;
            double dmg = BlockData.damagePerTick(id, item, efficiency, haste, fatigue, (i & 1) == 1, aqua, i < 2);
            if (Double.isNaN(dmg)) return;
            if (Double.isInfinite(dmg)) return;
            progress += dmg * ticks[i];
        }
        double min = opt("min-progress", 0.9);
        if (progress < min) {
            int total = ticks[0] + ticks[1] + ticks[2] + ticks[3];
            flag(d, Math.min(5, 1 + (min - progress) * 4), "progress=" + Text.fmt(progress * 100) + "% block=" + id
                    + " ticks=" + total + " tool=" + item);
            if (mitigates()) e.setCancelled(true);
        }
    }
}
