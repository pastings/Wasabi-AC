package dev.wasabi.checks.chat;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.EventCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Text;
import org.bukkit.event.player.AsyncPlayerChatEvent;

import java.util.ArrayDeque;

/** Too many chat messages in a short window, or messages sent faster than a human can type. */
public final class MessageFloodingCheck extends Check implements EventCheck {

    private static final class State {
        final ArrayDeque<Long> times = new ArrayDeque<Long>();
    }

    public MessageFloodingCheck() {
        super("MessageFlooding", CheckCategory.CHAT, "Sending chat messages too quickly", false);
    }

    @Override
    protected Object createState() {
        return new State();
    }

    @Override
    public void onChat(PlayerData d, AsyncPlayerChatEvent e) {
        State s;
        synchronized (d) {
            s = state(d);
        }
        long now = System.currentTimeMillis();
        long window = (long) (opt("window-seconds", 5) * 1000);
        int max = optInt("max-messages", 5);
        long minDelay = (long) opt("min-delay-ms", 300);
        int count;
        long sinceLast;
        synchronized (s) {
            sinceLast = s.times.isEmpty() ? Long.MAX_VALUE : now - s.times.peekLast();
            while (!s.times.isEmpty() && now - s.times.peekFirst() > window) s.times.pollFirst();
            s.times.add(now);
            count = s.times.size();
        }
        String reason = null;
        if (count > max) reason = count + " messages in " + (window / 1000) + "s";
        else if (sinceLast < minDelay && e.getMessage().length() > 3) reason = "message " + sinceLast + "ms after the previous one";
        if (reason == null) return;
        flag(d, reason);
        if (mitigates()) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(Text.color(plugin.getConfiguration().msg("chat-flood-blocked")));
        }
    }
}
