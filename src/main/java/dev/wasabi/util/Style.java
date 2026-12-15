package dev.wasabi.util;

import dev.wasabi.config.WasabiConfig;

import java.util.Locale;

/**
 * Wasabi's chat theme. Every staff-facing message is written with theme tokens and rendered here, so the whole
 * plugin follows one colour scheme that can be changed in config.yml ({@code theme.*}).
 * <p>
 * The default look is built on the alert format of the specification
 * ({@code &8&l[ &2&lWasabi &8&l] &l&r» &2<player> &rflagged &2<cheat>}): dark grey brackets, bold dark green brand,
 * white text and dark green highlights. Multi-line output is drawn as a "panel": a green corner opens it with the
 * brand and the title, a green rail runs down the left edge, and a green corner with a grey rule closes it. Every
 * glyph used ({@code ┌ │ └ » · |}) lives in the 1.8 default font page, so it renders sharp, not in the blurry
 * unicode fallback font.
 * <p>
 * Tokens: {@code {p}} primary, {@code {a}} accent, {@code {t}} text, {@code {v}} value, {@code {m}} muted,
 * {@code {g}} good, {@code {w}} warning, {@code {b}} bad, {@code {brand}}, {@code {bullet}}, {@code {arrow}},
 * {@code {rail}} (the panel's left edge). Legacy {@code &} codes work as well.
 */
public final class Style {

    public static final String DEFAULT_BRAND = "&8&l[ &2&lWasabi &8&l]";
    public static final String DEFAULT_PREFIX = "&8&l[ &2&lWasabi &8&l] &l&r» &r";

    private static volatile String primary = "&2", accent = "&a", text = "&f", value = "&2", muted = "&8",
            good = "&a", warn = "&2", bad = "&2&l", brand = DEFAULT_BRAND, bullet = "·", arrow = "»",
            rail = "&2│", prefix = DEFAULT_PREFIX, meterLow = "&a", meterMid = "&2", meterHigh = "&2&l";

    private Style() {
    }

    public static void configure(WasabiConfig c) {
        primary = c.str("theme.primary", "&2");
        accent = c.str("theme.accent", "&a");
        text = c.str("theme.text", "&f");
        value = c.str("theme.value", "&2");
        muted = c.str("theme.muted", "&8");
        good = c.str("theme.good", "&a");
        warn = c.str("theme.warning", "&2");
        bad = c.str("theme.bad", "&2&l");
        brand = c.str("theme.brand", DEFAULT_BRAND);
        bullet = c.str("theme.bullet", "·");
        arrow = c.str("theme.arrow", "»");
        rail = c.str("theme.rail", "&2│");
        meterLow = c.str("theme.meter-low", "&a");
        meterMid = c.str("theme.meter-mid", "&2");
        meterHigh = c.str("theme.meter-high", "&2&l");
        prefix = c.str("general.prefix", DEFAULT_PREFIX);
    }

    /** Replaces theme tokens and translates colour codes. */
    public static String fmt(String s) {
        return Text.color(s);
    }

    /** Replaces theme tokens only (used by {@link Text#color(String)}). */
    static String tokens(String s) {
        if (s.indexOf('{') < 0) return s;
        return s.replace("{p}", primary).replace("{a}", accent).replace("{t}", text).replace("{v}", value)
                .replace("{m}", muted).replace("{g}", good).replace("{w}", warn).replace("{b}", bad)
                .replace("{brand}", brand).replace("{bullet}", bullet).replace("{arrow}", arrow).replace("{rail}", rail);
    }

    /** One-line reply prefix: the spec's "[ Wasabi ] » ". */
    public static String prefix() {
        return fmt(prefix);
    }

    /** Opens a panel: "┌ [ Wasabi ] TITLE". */
    public static String header(String title) {
        return fmt(primary + "┌ {brand} {t}&l" + title);
    }

    /** Closes a panel: "└──────" fading into a grey rule. */
    public static String footer() {
        return fmt(primary + "└" + primary + "&m      " + muted + "&m                                        ");
    }

    /** A panel row: "│ Label » value". */
    public static String row(String label, String val) {
        return fmt("{rail} {t}" + label + " {m}{arrow} {v}" + val);
    }

    /** A free-form panel line: "│ text". */
    public static String line(String s) {
        return fmt("{rail} " + s);
    }

    /** A section title inside a panel. */
    public static String section(String title) {
        return fmt("{rail} {p}&l" + title);
    }

    /** Indented panel line. */
    public static String sub(String s) {
        return fmt("{rail}   {m}" + s);
    }

    /** Raw rail for building component lines. */
    public static String rail() {
        return fmt("{rail} ");
    }

    public static String success(String s) {
        return prefix() + fmt("{g}" + s);
    }

    public static String info(String s) {
        return prefix() + fmt("{t}" + s);
    }

    public static String error(String s) {
        return prefix() + fmt("{b}" + s);
    }

    public static String warning(String s) {
        return prefix() + fmt("{w}" + s);
    }

    public static String ping(int ms) {
        String c = ms < 0 ? muted : ms <= 80 ? good : ms <= 150 ? warn : bad;
        return c + (ms < 0 ? "?" : Integer.toString(ms)) + "ms";
    }

    public static String tps(double tps) {
        String c = tps >= 19.0 ? good : tps >= 16.0 ? warn : bad;
        return c + String.format(Locale.ROOT, "%.1f", Math.min(20.0, tps));
    }

    /** Colour of a violation level relative to the alert and escalation thresholds. */
    public static String vlColor(double vl, double alert, double escalated) {
        if (vl >= escalated) return bad;
        if (vl >= alert) return warn;
        if (vl > 0) return value;
        return muted;
    }

    /**
     * The Wasabi meter: {@code [|||||||···]}. Filled segments run through a heat gradient by position (green, then
     * yellow from the alert mark, red from the escalation mark), so the bar itself shows where the thresholds are.
     */
    public static String bar(double val, double max, int length, double alert, double escalated) {
        if (max <= 0) max = 1;
        int filled = (int) Math.round(Math.max(0, Math.min(1, val / max)) * length);
        if (val > 0 && filled == 0) filled = 1;
        double alertMark = Math.min(1, alert / max), escMark = Math.min(1, escalated / max);
        StringBuilder sb = new StringBuilder(muted).append('[');
        String current = null;
        for (int i = 0; i < length; i++) {
            double pos = (i + 0.5) / length;
            String c = i >= filled ? muted : pos >= escMark ? meterHigh : pos >= alertMark ? meterMid : meterLow;
            if (!c.equals(current)) {
                sb.append(c);
                current = c;
            }
            sb.append(i >= filled ? '·' : '|');
        }
        return sb.append(muted).append(']').toString();
    }

    public static String onOff(boolean on) {
        return on ? good + "on" : bad + "off";
    }

    public static String yesNo(boolean yes) {
        return yes ? good + "yes" : muted + "no";
    }

    public static String primary() {
        return primary;
    }

    public static String accent() {
        return accent;
    }

    public static String text() {
        return text;
    }

    public static String value() {
        return value;
    }

    public static String muted() {
        return muted;
    }

    public static String good() {
        return good;
    }

    public static String warn() {
        return warn;
    }

    public static String bad() {
        return bad;
    }
}
