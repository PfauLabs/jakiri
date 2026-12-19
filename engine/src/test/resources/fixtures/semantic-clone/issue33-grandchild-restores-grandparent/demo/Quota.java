package demo;

public class Quota {
    protected int adjust(int base, int delta) {
        var sum = base + delta;
        var clamped = Math.max(0, sum);
        var scaled = clamped * 2;
        return Math.min(scaled, 1000);
    }
}
