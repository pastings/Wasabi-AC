package dev.wasabi.checks.chat;

import dev.wasabi.detection.Check;
import dev.wasabi.detection.CheckCategory;
import dev.wasabi.detection.EventCheck;
import dev.wasabi.player.PlayerData;
import dev.wasabi.util.Text;
import org.bukkit.event.player.AsyncPlayerChatEvent;

import java.util.ArrayDeque;
import java.util.Locale;

/** Repeating the same (or nearly the same) chat message. Runs on the async chat thread. */
public final class ChatSpamCheck extends Check implements EventCheck {

    private static final class State {
        final ArrayDeque<String> recent = new ArrayDeque<String>();
        final ArrayDeque<Long> times = new ArrayDeque<Long>();
        int repeats;
    }

    public ChatSpamCheck() {
        super("ChatSpam", CheckCategory.CHAT, "Repeating chat messages", false);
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
        String norm = normalize(e.getMessage());
        if (norm.length() < optInt("min-length", 3)) return;
        long now = System.currentTimeMillis();
        long window = (long) (opt("window-seconds", 30) * 1000);
        boolean repeated = false;
        synchronized (s) {
            while (!s.times.isEmpty() && now - s.times.peekFirst() > window) {
                s.times.pollFirst();
                s.recent.pollFirst();
            }
            for (String old : s.recent) {
                if (similarity(old, norm) >= opt("similarity", 0.85)) {
                    repeated = true;
                    break;
                }
            }
            s.recent.add(norm);
            s.times.add(now);
            if (s.recent.size() > 5) {
                s.recent.pollFirst();
                s.times.pollFirst();
            }
            s.repeats = repeated ? s.repeats + 1 : 0;
            if (s.repeats < optInt("max-repeats", 2)) return;
        }
        flag(d, "repeated message x" + (s.repeats + 1));
        if (mitigates()) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(Text.color(plugin.getConfiguration().msg("chat-spam-blocked")));
        }
    }

    static String normalize(String s) {
        StringBuilder b = new StringBuilder(s.length());
        char last = 0;
        for (char c : Text.strip(s).toLowerCase(Locale.ROOT).toCharArray()) {
            if (!Character.isLetterOrDigit(c)) continue;
            if (c == last) continue; // "hiiiii" == "hi"
            b.append(c);
            last = c;
        }
        return b.toString();
    }

    /** 1 - normalised Levenshtein distance. */
    static double similarity(String a, String b) {
        if (a.equals(b)) return 1;
        int n = a.length(), m = b.length();
        if (n == 0 || m == 0) return 0;
        if (Math.abs(n - m) > Math.max(n, m) / 2) return 0;
        int[] prev = new int[m + 1], cur = new int[m + 1];
        for (int j = 0; j <= m; j++) prev[j] = j;
        for (int i = 1; i <= n; i++) {
            cur[0] = i;
            for (int j = 1; j <= m; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return 1.0 - prev[m] / (double) Math.max(n, m);
    }
}
