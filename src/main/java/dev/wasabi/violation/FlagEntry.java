package dev.wasabi.violation;

/** One entry of a player's recent in-memory flag history. */
public final class FlagEntry {
    public final String check;
    public final String category;
    public final double vl;
    public final String info;
    public final long time;
    public final int ping;
    public final double tps;
    public final boolean experimental;

    public FlagEntry(String check, String category, double vl, String info, long time, int ping, double tps, boolean experimental) {
        this.check = check;
        this.category = category;
        this.vl = vl;
        this.info = info;
        this.time = time;
        this.ping = ping;
        this.tps = tps;
        this.experimental = experimental;
    }
}
