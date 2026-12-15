package dev.wasabi.ml.report;

import java.util.Locale;

/**
 * Small static SVG charts for report.md (GitHub renders them as images). Light card surface so they read on light
 * and dark pages; categorical colours in a fixed order (validated reference palette, slots 1-3); thin marks with
 * rounded data ends; recessive grid; text in text colours; a legend whenever there are two or more series. Every
 * chart in the report is paired with a table of the same numbers.
 */
public final class Svg {

    public static final String[] SERIES = {"#257de0", "#f47230", "#00b894"};
    private static final String SURFACE = "#ffffff", TEXT = "#191919", TEXT2 = "#666666", GRID = "#e6e6e6", AXIS = "#bdbdbd";
    private static final String FONT = "font-family=\"-apple-system,Segoe UI,Helvetica,Arial,sans-serif\"";

    private Svg() {
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    static String f(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private static StringBuilder open(int w, int h, String title, String subtitle) {
        StringBuilder b = new StringBuilder();
        b.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"").append(w).append("\" height=\"").append(h)
                .append("\" viewBox=\"0 0 ").append(w).append(' ').append(h).append("\" role=\"img\" aria-label=\"").append(esc(title)).append("\">\n");
        b.append("<rect x=\"0.5\" y=\"0.5\" width=\"").append(w - 1).append("\" height=\"").append(h - 1)
                .append("\" rx=\"8\" fill=\"").append(SURFACE).append("\" stroke=\"").append(GRID).append("\"/>\n");
        b.append("<text x=\"20\" y=\"30\" ").append(FONT).append(" font-size=\"16\" font-weight=\"600\" fill=\"").append(TEXT).append("\">")
                .append(esc(title)).append("</text>\n");
        if (subtitle != null) {
            b.append("<text x=\"20\" y=\"50\" ").append(FONT).append(" font-size=\"12\" fill=\"").append(TEXT2).append("\">")
                    .append(esc(subtitle)).append("</text>\n");
        }
        return b;
    }

    private static void legend(StringBuilder b, String[] names, int x, int y) {
        if (names.length < 2) return;
        for (int i = 0; i < names.length; i++) {
            b.append("<rect x=\"").append(x).append("\" y=\"").append(y - 9).append("\" width=\"10\" height=\"10\" rx=\"2\" fill=\"")
                    .append(SERIES[i]).append("\"/>");
            b.append("<text x=\"").append(x + 15).append("\" y=\"").append(y).append("\" ").append(FONT).append(" font-size=\"12\" fill=\"")
                    .append(TEXT).append("\">").append(esc(names[i])).append("</text>\n");
            x += 30 + names[i].length() * 7;
        }
    }

    private static void text(StringBuilder b, double x, double y, String anchor, int size, String color, String s) {
        b.append("<text x=\"").append(f(x)).append("\" y=\"").append(f(y)).append("\" text-anchor=\"").append(anchor).append("\" ")
                .append(FONT).append(" font-size=\"").append(size).append("\" fill=\"").append(color).append("\">").append(esc(s)).append("</text>\n");
    }

    /** Horizontal bar with a rounded end at the value and a square end on the baseline. */
    private static void hbar(StringBuilder b, double x0, double y, double len, double h, String color) {
        if (len <= 0.5) return;
        double r = Math.min(4, Math.min(len, h) / 2);
        b.append("<path d=\"M").append(f(x0)).append(' ').append(f(y)).append("H").append(f(x0 + len - r))
                .append("Q").append(f(x0 + len)).append(' ').append(f(y)).append(' ').append(f(x0 + len)).append(' ').append(f(y + r))
                .append("V").append(f(y + h - r)).append("Q").append(f(x0 + len)).append(' ').append(f(y + h)).append(' ')
                .append(f(x0 + len - r)).append(' ').append(f(y + h)).append("H").append(f(x0)).append("Z\" fill=\"").append(color).append("\"/>\n");
    }

    /**
     * Horizontal bars: one row per label, one bar per series (values in [0, max]). {@code fmt} formats value labels
     * shown at the end of each bar.
     */
    public static String bars(String title, String subtitle, String[] labels, String[] series, double[][] values, double max, String fmt) {
        int labelW = 190, plotW = 430, rowH = series.length > 1 ? 12 * series.length + 10 : 22, top = subtitle != null ? 92 : 72;
        int h = top + labels.length * rowH + 40, w = labelW + plotW + 90;
        StringBuilder b = open(w, h, title, subtitle);
        legend(b, series, 20, top - 18);
        double x0 = labelW;
        for (int t = 0; t <= 4; t++) {
            double x = x0 + plotW * t / 4.0;
            b.append("<line x1=\"").append(f(x)).append("\" y1=\"").append(top - 6).append("\" x2=\"").append(f(x)).append("\" y2=\"")
                    .append(top + labels.length * rowH).append("\" stroke=\"").append(t == 0 ? AXIS : GRID).append("\" stroke-width=\"1\"/>\n");
            text(b, x, top + labels.length * rowH + 16, "middle", 11, TEXT2, String.format(Locale.ROOT, fmt, max * t / 4.0));
        }
        double barH = series.length > 1 ? (rowH - 8) / (double) series.length - 1 : rowH - 8;
        for (int i = 0; i < labels.length; i++) {
            double y = top + i * rowH + 4;
            text(b, labelW - 10, y + (rowH - 8) / 2.0 + 4, "end", 12, TEXT, labels[i]);
            for (int s = 0; s < series.length; s++) {
                double v = values[s][i], len = Math.max(0, Math.min(1, v / max)) * plotW;
                double yy = y + s * (barH + 2);
                hbar(b, x0, yy, len, barH, SERIES[s]);
                // with several series the table next to the chart carries the exact values; labels would collide
                if (series.length == 1) text(b, x0 + len + 6, yy + barH / 2 + 4, "start", 11, TEXT2, String.format(Locale.ROOT, fmt, v));
            }
        }
        return b.append("</svg>\n").toString();
    }

    /** Line chart over x and y in [0, xMax] x [0, yMax]; each series is {xs, ys}. */
    public static String lines(String title, String subtitle, String xLabel, String yLabel, String[] series, double[][][] data,
                               double xMax, double yMax, boolean diagonal) {
        int w = 560, h = 420, left = 64, right = 24, top = subtitle != null ? 84 : 64, bottom = 56;
        double pw = w - left - right, ph = h - top - bottom;
        StringBuilder b = open(w, h, title, subtitle);
        legend(b, series, left, top - 14);
        for (int t = 0; t <= 4; t++) {
            double x = left + pw * t / 4.0, y = top + ph - ph * t / 4.0;
            b.append("<line x1=\"").append(f(left)).append("\" y1=\"").append(f(y)).append("\" x2=\"").append(f(left + pw)).append("\" y2=\"")
                    .append(f(y)).append("\" stroke=\"").append(t == 0 ? AXIS : GRID).append("\"/>\n");
            text(b, left - 8, y + 4, "end", 11, TEXT2, String.format(Locale.ROOT, yMax <= 1 ? "%.2f" : "%.0f", yMax * t / 4.0));
            text(b, x, top + ph + 18, "middle", 11, TEXT2, String.format(Locale.ROOT, xMax <= 1 ? "%.2f" : "%.0f", xMax * t / 4.0));
        }
        text(b, left + pw / 2, h - 14, "middle", 12, TEXT, xLabel);
        b.append("<text transform=\"translate(18 ").append(f(top + ph / 2)).append(") rotate(-90)\" text-anchor=\"middle\" ").append(FONT)
                .append(" font-size=\"12\" fill=\"").append(TEXT).append("\">").append(esc(yLabel)).append("</text>\n");
        if (diagonal) {
            b.append("<line x1=\"").append(f(left)).append("\" y1=\"").append(f(top + ph)).append("\" x2=\"").append(f(left + pw))
                    .append("\" y2=\"").append(f(top)).append("\" stroke=\"").append(AXIS).append("\" stroke-dasharray=\"4 4\"/>\n");
        }
        for (int s = 0; s < data.length; s++) {
            StringBuilder p = new StringBuilder();
            for (int i = 0; i < data[s][0].length; i++) {
                double x = left + Math.min(1, data[s][0][i] / xMax) * pw, y = top + ph - Math.min(1, data[s][1][i] / yMax) * ph;
                p.append(i == 0 ? "M" : "L").append(f(x)).append(' ').append(f(y));
            }
            b.append("<path d=\"").append(p).append("\" fill=\"none\" stroke=\"").append(SERIES[s])
                    .append("\" stroke-width=\"2\" stroke-linejoin=\"round\" stroke-linecap=\"round\"/>\n");
        }
        return b.append("</svg>\n").toString();
    }

    /** Vertical grouped bars over bins (counts or shares), e.g. a histogram per class. */
    public static String columns(String title, String subtitle, String xLabel, String[] bins, String[] series, double[][] values, double max, String fmt) {
        int left = 56, top = subtitle != null ? 84 : 64, ph = 240, bottom = 60;
        double groupW = Math.max(22, 520.0 / bins.length);
        int w = (int) (left + groupW * bins.length + 24), h = top + ph + bottom;
        StringBuilder b = open(Math.max(w, 420), h, title, subtitle);
        legend(b, series, left, top - 14);
        double pw = groupW * bins.length;
        for (int t = 0; t <= 4; t++) {
            double y = top + ph - ph * t / 4.0;
            b.append("<line x1=\"").append(left).append("\" y1=\"").append(f(y)).append("\" x2=\"").append(f(left + pw)).append("\" y2=\"")
                    .append(f(y)).append("\" stroke=\"").append(t == 0 ? AXIS : GRID).append("\"/>\n");
            text(b, left - 8, y + 4, "end", 11, TEXT2, String.format(Locale.ROOT, fmt, max * t / 4.0));
        }
        double bw = (groupW - 6) / series.length - 2;
        for (int i = 0; i < bins.length; i++) {
            double gx = left + i * groupW + 3;
            for (int s = 0; s < series.length; s++) {
                double v = Math.max(0, Math.min(1, values[s][i] / max)) * ph;
                if (v < 0.5) continue;
                double x = gx + s * (bw + 2), y = top + ph - v, r = Math.min(4, Math.min(bw, v) / 2);
                b.append("<path d=\"M").append(f(x)).append(' ').append(f(top + ph)).append("V").append(f(y + r)).append("Q").append(f(x))
                        .append(' ').append(f(y)).append(' ').append(f(x + r)).append(' ').append(f(y)).append("H").append(f(x + bw - r))
                        .append("Q").append(f(x + bw)).append(' ').append(f(y)).append(' ').append(f(x + bw)).append(' ').append(f(y + r))
                        .append("V").append(f(top + ph)).append("Z\" fill=\"").append(SERIES[s]).append("\"/>\n");
            }
            if (bins.length <= 12 || i % 2 == 0) text(b, gx + (groupW - 6) / 2, top + ph + 16, "middle", 10, TEXT2, bins[i]);
        }
        text(b, left + pw / 2, h - 16, "middle", 12, TEXT, xLabel);
        return b.append("</svg>\n").toString();
    }
}
