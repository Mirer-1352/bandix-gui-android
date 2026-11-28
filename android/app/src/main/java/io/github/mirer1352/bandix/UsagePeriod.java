package io.github.mirer1352.bandix;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;

enum UsagePeriod {
    TODAY("今天", 0),
    LAST_DAY("过去 24 小时", 1),
    LAST_WEEK("过去 7 天", 7),
    LAST_MONTH("过去 30 天", 30),
    CUMULATIVE("累计", 0);

    static final String[] LABELS = Arrays.stream(values()).map(period -> period.label).toArray(String[]::new);
    private final String label;
    private final int days;

    UsagePeriod(String label, int days) {
        this.label = label;
        this.days = days;
    }

    long startMillis(long end) {
        if (this != TODAY) return end - days * TimelineHistory.DAY;
        ZoneId zone = ZoneId.systemDefault();
        return Instant.ofEpochMilli(end).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli();
    }
}
