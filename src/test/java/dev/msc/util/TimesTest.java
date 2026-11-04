package dev.msc.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * 时长进位的对照测试：界面上那个「运行时长」必须能一眼读出量级，
 * 所以 1000ms 之后要立刻换成 s/min/h/d/m/y，而且最多报两位。
 */
class TimesTest {

    @Test
    void underOneSecondStaysInMilliseconds() {
        assertEquals("0ms", Times.human(0));
        assertEquals("999ms", Times.human(999));
        // 计时还没开始 / 已经定格在 0，不能让界面看到 -1ms 这种东西
        assertEquals("0ms", Times.human(-1));
    }

    @Test
    void carriesIntoSeconds() {
        assertEquals("1s", Times.human(1_000));
        assertEquals("26s", Times.human(26_500));
        assertEquals("59s", Times.human(59_999));
    }

    @Test
    void carriesIntoMinutesAndStopsAtTwoParts() {
        assertEquals("1min", Times.human(60_000));
        assertEquals("1min 5s", Times.human(65_000));
        // 65 秒之外再大一位：1min 59s 够了，后面的 ms 不进界面
        assertEquals("1min 59s", Times.human(119_000));
    }

    @Test
    void carriesIntoHoursDaysMonthsYears() {
        assertEquals("1h", Times.human(3_600_000));
        assertEquals("1h 5min", Times.human(3_900_000));
        assertEquals("1d 1h", Times.human(24L * 3_600_000 + 3_600_000));
        assertEquals("1m 1d", Times.human(31L * 24 * 3_600_000));
        assertEquals("1y 1m", Times.human(400L * 24 * 3_600_000));
    }
}
