package dev.wasabi.util;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Duration parsing ("7d12h", "30m", "perm") and formatting. */
public final class TimeUtil {

    private static final Pattern PART = Pattern.compile("(\\d+)\\s*(y|mo|w|d|h|m|s)", Pattern.CASE_INSENSITIVE);
    private static final Pattern FULL = Pattern.compile("^((\\d+)\\s*(y|mo|w|d|h|m|s))+$", Pattern.CASE_INSENSITIVE);

    private TimeUtil() {
    }

    public static boolean isDuration(String s) {
        if (s == null) return false;
        String l = s.toLowerCase(Locale.ROOT);
        return l.equals("perm") || l.equals("permanent") || FULL.matcher(l).matches();
    }

    /** @return milliseconds, or -1 for permanent. Throws IllegalArgumentException on bad input. */
    public static long parseDuration(String s) {
        String l = s.toLowerCase(Locale.ROOT).trim();
        if (l.equals("perm") || l.equals("permanent") || l.equals("-1")) return -1L;
        if (!FULL.matcher(l).matches()) throw new IllegalArgumentException("Invalid duration: " + s);
        Matcher m = PART.matcher(l);
        long total = 0;
        while (m.find()) {
            long n = Long.parseLong(m.group(1));
            String u = m.group(2);
            long mul;
            if (u.equals("y")) mul = 365L * 86400000L;
            else if (u.equals("mo")) mul = 30L * 86400000L;
            else if (u.equals("w")) mul = 7L * 86400000L;
            else if (u.equals("d")) mul = 86400000L;
            else if (u.equals("h")) mul = 3600000L;
            else if (u.equals("m")) mul = 60000L;
            else mul = 1000L;
            total += n * mul;
        }
        if (total <= 0) throw new IllegalArgumentException("Duration must be positive: " + s);
        return total;
    }

    public static String formatDuration(long ms) {
        if (ms < 0) return "Permanent";
        long s = ms / 1000;
        long d = s / 86400;
        s %= 86400;
        long h = s / 3600;
        s %= 3600;
        long m = s / 60;
        s %= 60;
        StringBuilder sb = new StringBuilder();
        if (d > 0) sb.append(d).append("d ");
        if (h > 0) sb.append(h).append("h ");
        if (m > 0) sb.append(m).append("m ");
        if (s > 0 || sb.length() == 0) sb.append(s).append("s");
        return sb.toString().trim();
    }

    public static String formatDate(long time, String pattern) {
        SimpleDateFormat f;
        try {
            f = new SimpleDateFormat(pattern, Locale.ENGLISH);
        } catch (IllegalArgumentException e) {
            f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.ENGLISH);
        }
        f.setTimeZone(TimeZone.getDefault());
        return f.format(new Date(time));
    }
}
