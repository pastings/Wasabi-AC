package dev.wasabi.violation;

import java.util.HashSet;
import java.util.Set;

/** Violation state of one player for one check. Main thread only. */
public final class ViolationRecord {

    public final String check;
    public double vl;
    public long lastFlag;
    public long lastDecay = System.currentTimeMillis();
    public int flags;
    public int flagsThisSession;
    public double peak;
    /** Punishment thresholds already executed while the VL stayed above them (prevents duplicates). */
    public final Set<Double> executedThresholds = new HashSet<Double>();
    public boolean escalatedAlerted;
    /** VL rate limiting: start of the current one-second window and VL added in it. */
    public long rateWindowStart;
    public double rateWindowVl;

    public ViolationRecord(String check) {
        this.check = check;
    }

    public void reset() {
        vl = 0;
        executedThresholds.clear();
        escalatedAlerted = false;
    }
}
