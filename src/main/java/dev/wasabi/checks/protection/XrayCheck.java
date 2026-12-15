package dev.wasabi.checks.protection;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.EventCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Text;
import org.bukkit.GameMode;
import org.bukkit.event.block.BlockBreakEvent;

import java.util.ArrayDeque;

/**
 * Statistical X-ray analysis: the share of valuable ores among blocks mined underground. This cannot prove X-ray
 * on its own (lucky caves, branch mining near lava pools), so by default it only alerts staff. For prevention,
 * use Spigot's built-in anti-xray engine (spigot.yml); Wasabi reports its status at startup.
 */
public final class XrayCheck extends Check implements EventCheck {

    private static final class State {
        final ArrayDeque<Boolean> window = new ArrayDeque<Boolean>();
        int ores;
        long lastFlag;
    }

    public XrayCheck() {
        super("Xray", CheckCategory.PROTECTION, "Mining an improbable share of valuable ores", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBlockBreak(PlayerData d, BlockBreakEvent e) {
        if (e.getPlayer().getGameMode() == GameMode.CREATIVE) return;
        if (e.getBlock().getY() > optInt("max-y", 40)) return;
        int id = e.getBlock().getTypeId();
        boolean ore = id == 56 || id == 14 || id == 129; // diamond, gold, emerald ore
        boolean filler = id == 1 || id == 3 || id == 13 || id == 16 || id == 15 || id == 73 || id == 74 || id == 21;
        if (!ore && !filler) return;
        State s;
        synchronized (d) {
            s = state(d);
        }
        s.window.add(ore);
        if (ore) s.ores++;
        int size = optInt("window", 300);
        while (s.window.size() > size) {
            if (s.window.pollFirst()) s.ores--;
        }
        if (s.window.size() < optInt("min-blocks", 100) || s.ores < optInt("min-ores", 12)) return;
        double ratio = s.ores / (double) s.window.size();
        long now = System.currentTimeMillis();
        if (ratio > opt("max-ratio", 0.08) && now - s.lastFlag > 60000) {
            s.lastFlag = now;
            flag(d, s.ores + " valuable ores in " + s.window.size() + " underground blocks (" + Text.fmt(ratio * 100) + "%)");
        }
    }
}
