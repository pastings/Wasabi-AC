package dev.wasabi.checks.chat;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.EventCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Text;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;

/** Command spam (main thread). Commands listed in options.ignored are not counted. */
public final class ExcessiveCommandsCheck extends Check implements EventCheck {

    private static final class State {
        final ArrayDeque<Long> times = new ArrayDeque<Long>();
    }

    public ExcessiveCommandsCheck() {
        super("ExcessiveCommands", CheckCategory.CHAT, "Sending commands too quickly", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onCommand(PlayerData d, PlayerCommandPreprocessEvent e) {
        String label = e.getMessage().length() > 1 ? e.getMessage().substring(1).split(" ", 2)[0].toLowerCase(Locale.ROOT) : "";
        List<String> ignored = getSettings().getStringList("ignored");
        for (String i : ignored) if (i.equalsIgnoreCase(label)) return;
        State s;
        synchronized (d) {
            s = state(d);
        }
        long now = System.currentTimeMillis();
        long window = (long) (opt("window-seconds", 5) * 1000);
        int count;
        synchronized (s) {
            while (!s.times.isEmpty() && now - s.times.peekFirst() > window) s.times.pollFirst();
            s.times.add(now);
            count = s.times.size();
        }
        if (count > optInt("max-commands", 8)) {
            flag(d, count + " commands in " + (window / 1000) + "s");
            if (mitigates()) {
                e.setCancelled(true);
                e.getPlayer().sendMessage(Text.color(plugin.getConfiguration().msg("command-flood-blocked")));
            }
        }
    }
}
