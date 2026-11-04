package dev.msc.util;

/**
 * 时长读数。超过 1000ms 就往前进位，单位依次 s、min、h、d、m、y ——
 * 界面里「26466ms」这种读数没人能在两秒内看出那是半分钟还是半小时。
 */
public final class Times {
    private record Unit(long size, String label) {
    }

    /** 月按 30 天、年按 365 天：这是给人看的读数，不是日历运算。 */
    private static final Unit[] UNITS = {
            new Unit(365 * 24 * 3600_000L, "y"),
            new Unit(30 * 24 * 3600_000L, "m"),
            new Unit(24 * 3600_000L, "d"),
            new Unit(3600_000L, "h"),
            new Unit(60_000L, "min"),
            new Unit(1000L, "s"),
    };

    /**
     * 取最大的那个非零单位，再带一位更小的余数（有余数的话）。
     * 999 → "999ms"；26_500 → "26s"；65_000 → "1min 5s"；90_000_000 → "1d 1h"。
     */
    public static String human(long millis) {
        if (millis < 1000) {
            return Math.max(0, millis) + "ms";
        }
        StringBuilder text = new StringBuilder();
        long rest = millis;
        for (Unit unit : UNITS) {
            if (rest < unit.size()) {
                continue;
            }
            long amount = rest / unit.size();
            rest -= amount * unit.size();
            if (amount == 0) {
                continue;
            }
            if (!text.isEmpty()) {
                text.append(' ');
            }
            text.append(amount).append(unit.label());
            // 只报到第二位：1d 13h 够了，1d 13h 44min 5s 是读数不是电报
            if (rest == 0 || text.chars().filter(c -> c == ' ').count() >= 1) {
                break;
            }
        }
        return text.toString();
    }

    private Times() {
    }
}
