package demo;

public class RelaxedQuota extends StrictQuota {
    @Override
    public int adjust(int base, int delta) {
        var sum = base + delta;
        var clamped = Math.max(0, sum);
        var scaled = clamped * 2;
        return Math.min(scaled, 1000);
    }
}
