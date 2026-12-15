package dev.wasabi.config;

import dev.wasabi.util.TimeUtil;

import java.util.Locale;

/**
 * One rung of a check's punishment ladder, parsed from strings such as:
 * <pre>
 *   "30:kick"
 *   "40:ban"            (permanent)
 *   "40:ban:7d"         (temporary)
 *   "25:command:say %player% is suspicious"
 * </pre>
 */
public final class PunishmentStep {

    public enum Action { KICK, BAN, COMMAND }

    private final double threshold;
    private final Action action;
    private final long durationMs;
    private final String command;

    private PunishmentStep(double threshold, Action action, long durationMs, String command) {
        this.threshold = threshold;
        this.action = action;
        this.durationMs = durationMs;
        this.command = command;
    }

    public static PunishmentStep parse(String raw) {
        String[] parts = raw.split(":", 3);
        if (parts.length < 2) throw new IllegalArgumentException("Expected '<vl>:<action>[:arg]' but got '" + raw + "'");
        double vl;
        try {
            vl = Double.parseDouble(parts[0].trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid VL threshold in '" + raw + "'");
        }
        if (vl <= 0) throw new IllegalArgumentException("VL threshold must be positive in '" + raw + "'");
        String a = parts[1].trim().toLowerCase(Locale.ROOT);
        if (a.equals("kick")) return new PunishmentStep(vl, Action.KICK, 0, null);
        if (a.equals("ban")) {
            long d = parts.length == 3 ? TimeUtil.parseDuration(parts[2].trim()) : -1L;
            return new PunishmentStep(vl, Action.BAN, d, null);
        }
        if (a.equals("command") || a.equals("cmd")) {
            if (parts.length < 3 || parts[2].trim().isEmpty()) throw new IllegalArgumentException("Command step needs a command: '" + raw + "'");
            return new PunishmentStep(vl, Action.COMMAND, 0, parts[2].trim());
        }
        throw new IllegalArgumentException("Unknown punishment action '" + parts[1] + "' in '" + raw + "'");
    }

    public double getThreshold() {
        return threshold;
    }

    public Action getAction() {
        return action;
    }

    /** -1 = permanent. Only meaningful for BAN. */
    public long getDurationMs() {
        return durationMs;
    }

    public String getCommand() {
        return command;
    }

    @Override
    public String toString() {
        return num(threshold) + ":" + action.name().toLowerCase(Locale.ROOT)
                + (action == Action.BAN && durationMs > 0 ? ":" + TimeUtil.formatDuration(durationMs).replace(" ", "") : "")
                + (command != null ? ":" + command : "");
    }

    private static String num(double d) {
        return d == (long) d ? Long.toString((long) d) : Double.toString(d);
    }
}
