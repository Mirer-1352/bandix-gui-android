package io.github.mirer1352.bandix;

record TimelineScale(double base) {
    static final TimelineScale DEFAULT = new TimelineScale(5);
    static final long BYTES_PER_MIB = 1L << 20;

    TimelineScale {
        if (!Double.isFinite(base) || base <= 1) throw new IllegalArgumentException("请输入大于 1 的有限数字");
    }

    static TimelineScale parse(String input) {
        return new TimelineScale(Double.parseDouble(input.trim().replace(',', '.')));
    }

    static boolean includes(long bytes) {
        return bytes >= BYTES_PER_MIB;
    }

    double position(double bytes, double peakBytes) {
        if (bytes < BYTES_PER_MIB || peakBytes < BYTES_PER_MIB) return 0;
        // Normalize the logarithms after converting to MiB. The gain keeps the selected
        // base meaningful and log1p keeps an exact 1 MiB sample visible.
        return logMebibytes(Math.min(bytes, peakBytes) / BYTES_PER_MIB)
                / logMebibytes(peakBytes / BYTES_PER_MIB);
    }

    private double logMebibytes(double mebibytes) {
        double gain = base - 1;
        double scaled = gain * mebibytes;
        // At this magnitude, log(1 + x) equals log(x) to double precision.
        return Double.isInfinite(scaled) ? Math.log(gain) + Math.log(mebibytes) : Math.log1p(scaled);
    }
}
