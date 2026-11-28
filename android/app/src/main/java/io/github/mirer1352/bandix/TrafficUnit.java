package io.github.mirer1352.bandix;

import java.text.NumberFormat;

enum TrafficUnit {
    BYTE(1, 1024, new String[]{"B", "KiB", "MiB", "GiB", "TiB", "PiB", "EiB"}),
    BIT(8, 1000, new String[]{"bit", "kbit", "Mbit", "Gbit", "Tbit", "Pbit", "Ebit"});

    private final int multiplier;
    private final int radix;
    private final String[] units;

    TrafficUnit(int multiplier, int radix, String[] units) {
        this.multiplier = multiplier;
        this.radix = radix;
        this.units = units;
    }

    String volume(double bytes) {
        double size = bytes * multiplier;
        int unit = 0;
        while (size >= radix && unit < units.length - 1) {
            size /= radix;
            unit++;
        }
        NumberFormat format = NumberFormat.getNumberInstance();
        format.setMaximumFractionDigits(unit == 0 ? 0 : 1);
        return format.format(size) + " " + units[unit];
    }

    String rate(long bytesPerSecond) {
        return volume(bytesPerSecond) + "/s";
    }
}
