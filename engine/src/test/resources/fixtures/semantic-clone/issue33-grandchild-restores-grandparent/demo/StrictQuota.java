package demo;

public class StrictQuota extends Quota {
    @Override
    protected int adjust(int base, int delta) {
        var sum = base + delta;
        if (sum < 0) {
            throw new IllegalArgumentException("negative quota");
        }
        return Math.min(sum, 100);
    }
}
