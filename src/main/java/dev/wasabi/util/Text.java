package dev.wasabi.util;

import org.bukkit.ChatColor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Legacy '&' colour (plus {@link Style} theme tokens) and placeholder helpers. */
public final class Text {

    private Text() {
    }

    public static String color(String s) {
        return s == null ? "" : ChatColor.translateAlternateColorCodes('&', Style.tokens(s));
    }

    public static List<String> color(List<String> lines) {
        List<String> out = new ArrayList<String>(lines.size());
        for (String l : lines) out.add(color(l));
        return out;
    }

    public static String strip(String s) {
        return s == null ? "" : ChatColor.stripColor(s);
    }

    /** Replaces every %key% with its value. Values are inserted literally (colour codes in values are not translated). */
    public static String replace(String template, Map<String, String> values) {
        if (template == null) return "";
        String out = template;
        for (Map.Entry<String, String> e : values.entrySet()) {
            out = out.replace("%" + e.getKey() + "%", e.getValue() == null ? "" : e.getValue());
        }
        return out;
    }

    /** Escapes '&' and '§' so player-provided text can never inject colour codes into formatted messages. */
    public static String sanitize(String s) {
        if (s == null) return "";
        return s.replace('§', '?');
    }

    public static String fmt(double d) {
        if (d == (long) d) return Long.toString((long) d);
        return String.format(java.util.Locale.ROOT, "%.2f", d);
    }

    public static String fmt3(double d) {
        return String.format(java.util.Locale.ROOT, "%.3f", d);
    }

    public static String join(String[] args, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(args[i]);
        }
        return sb.toString();
    }

    /** Escapes a string for embedding inside a JSON string literal. */
    public static String json(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }
}
