package me.ahplugin;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class NumberUtil {
    private static final Pattern NUMBER = Pattern.compile("^(\\d+(?:\\.\\d+)?)([kmbt]?)$", Pattern.CASE_INSENSITIVE);

    private NumberUtil() {}

    /** "1500", "1.5k", "5m", "1.5b", "2t" -> number. Returns -1 when invalid. */
    public static double parse(String text) {
        if (text == null) return -1;
        Matcher m = NUMBER.matcher(text.trim().replace(",", "").replace("_", ""));
        if (!m.matches()) return -1;
        double v = Double.parseDouble(m.group(1));
        switch (m.group(2).toLowerCase(Locale.ROOT)) {
            case "k" -> v *= 1_000d;
            case "m" -> v *= 1_000_000d;
            case "b" -> v *= 1_000_000_000d;
            case "t" -> v *= 1_000_000_000_000d;
            default -> { }
        }
        return Double.isFinite(v) ? Math.round(v * 100d) / 100d : -1;
    }

    /** 1234567 -> "1,234,567"; 12.5 -> "12.50". */
    public static String format(double v) {
        return String.format(Locale.US, v == Math.floor(v) ? "%,.0f" : "%,.2f", v);
    }

    /** Milliseconds -> "47h 12m". */
    public static String timeLeft(long ms) {
        if (ms <= 0) return "Hết hạn";
        long minutes = Math.max(1, ms / 60_000L);
        return (minutes / 60) + "h " + (minutes % 60) + "m";
    }
}
