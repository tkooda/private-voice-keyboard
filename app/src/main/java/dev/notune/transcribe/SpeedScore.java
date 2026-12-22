package dev.notune.transcribe;

/**
 * The device speed score sent to the model site, and the site link.
 */
final class SpeedScore {

    /**
     * The value file of the best score since the last Android update: the
     * score, a space, and the Build.FINGERPRINT it was measured on.
     */
    static final String FILE = "speed_score";

    private SpeedScore() {}

    /**
     * The score of a measurement (giga multiply-adds per second) as sent:
     * rounded, at least 1; 0 when the measurement failed (0 or less).
     */
    static int round(float measured) {
        return measured > 0 ? Math.max(1, Math.round(measured)) : 0;
    }

    /**
     * The score to send: the higher of {@code score} and the {@code stored}
     * best, which counts only when it was measured on {@code fingerprint};
     * 0 when there is neither.
     */
    static int best(int score, String stored, String fingerprint) {
        int saved = 0;
        int space = stored == null ? -1 : stored.indexOf(' ');
        if (space > 0 && stored.substring(space + 1).equals(fingerprint)) {
            try {
                saved = Integer.parseInt(stored.substring(0, space));
            } catch (NumberFormatException e) {
                // A corrupt value counts as none.
            }
        }
        return Math.max(0, Math.max(score, saved));
    }

    /** The value to store for a best score; "" (no file) when there is none. */
    static String value(int best, String fingerprint) {
        return best > 0 ? best + " " + fingerprint : "";
    }

    /**
     * Device RAM in GB: {@code advertised} bytes (MemoryInfo.advertisedMem,
     * API 34+) when known, else {@code total} bytes, rounded up to whole
     * GiB; 0 when neither is known.
     */
    static int ramGb(long advertised, long total) {
        long bytes = advertised > 0 ? advertised : total;
        return bytes > 0 ? (int) ((bytes - 1) / (1L << 30) + 1) : 0;
    }

    /**
     * The model site link with the engine version, the RAM in GB and the
     * score; the RAM and the score only when known (above 0).
     */
    static String link(int ram, int score) {
        StringBuilder url = new StringBuilder(ModelStore.BROWSE_URL)
                .append("#e=").append(ModelStore.ENGINE_VERSION);
        if (ram > 0) url.append("&ram=").append(ram);
        if (score > 0) url.append("&bench=").append(score);
        return url.toString();
    }
}
