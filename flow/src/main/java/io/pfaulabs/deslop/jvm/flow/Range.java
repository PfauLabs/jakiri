package io.pfaulabs.deslop.jvm.flow;

import org.jspecify.annotations.Nullable;

/** The integers from {@code min} to {@code max}. A boolean is 0 or 1. */
public record Range(long min, long max) {
    static final Range BOOLEAN = new Range(0, 1);
    private static final Range INT = new Range(Integer.MIN_VALUE, Integer.MAX_VALUE);
    private static final Range LONG = new Range(Long.MIN_VALUE, Long.MAX_VALUE);

    static Range of(long value) {
        return new Range(value, value);
    }

    /** All the values of an integer type, or null for another type. */
    static @Nullable Range ofType(String type) {
        return switch (type) {
            case "boolean" -> BOOLEAN;
            case "byte" -> new Range(Byte.MIN_VALUE, Byte.MAX_VALUE);
            case "short" -> new Range(Short.MIN_VALUE, Short.MAX_VALUE);
            case "char" -> new Range(Character.MIN_VALUE, Character.MAX_VALUE);
            case "int" -> INT;
            case "long" -> LONG;
            default -> null;
        };
    }

    public boolean isSingle() {
        return min == max;
    }

    Range join(Range other) {
        return new Range(Math.min(min, other.min), Math.max(max, other.max));
    }

    /** What is in both, or null if nothing is. */
    @Nullable Range meet(Range other) {
        var low = Math.max(min, other.min);
        var high = Math.min(max, other.max);
        return low > high ? null : new Range(low, high);
    }

    /** The result of an operator on values of {@code type}, or all of its values if it may overflow. */
    static @Nullable Range compute(String operator, Range a, Range b, String type) {
        var all = ofType(type);
        if (all == null) {
            return null;
        }
        try {
            var result = switch (operator) {
                case "+" -> new Range(Math.addExact(a.min, b.min), Math.addExact(a.max, b.max));
                case "-" -> new Range(Math.subtractExact(a.min, b.max), Math.subtractExact(a.max, b.min));
                case "*" -> multiply(a, b);
                case "/" -> b.isSingle() && b.min > 0 ? new Range(a.min / b.min, a.max / b.min) : all;
                case "%" -> remainder(a, b, all);
                case "&" -> and(a, b, all);
                case ">>" -> b.isSingle() && b.min >= 0 && b.min < 32 ? new Range(a.min >> b.min, a.max >> b.min) : all;
                default -> all;
            };
            return result.min < all.min || result.max > all.max ? all : result;
        } catch (ArithmeticException e) {
            return all;
        }
    }

    private static Range multiply(Range a, Range b) {
        var products = new long[] {
            Math.multiplyExact(a.min, b.min),
            Math.multiplyExact(a.min, b.max),
            Math.multiplyExact(a.max, b.min),
            Math.multiplyExact(a.max, b.max),
        };
        var min = products[0];
        var max = products[0];
        for (var product : products) {
            min = Math.min(min, product);
            max = Math.max(max, product);
        }
        return new Range(min, max);
    }

    private static Range remainder(Range a, Range b, Range all) {
        if (!b.isSingle() || b.min == 0 || b.min == Long.MIN_VALUE) {
            return all;
        }
        var most = Math.abs(b.min) - 1;
        return new Range(a.min >= 0 ? 0 : -most, a.max <= 0 ? 0 : most);
    }

    private static Range and(Range a, Range b, Range all) {
        if (a.isSingle() && b.isSingle()) {
            return of(a.min & b.min);
        }
        if (b.min >= 0) {
            return new Range(0, b.max);
        }
        return a.min >= 0 ? new Range(0, a.max) : all;
    }

    /** Whether {@code a operator b} is true for all values. */
    static Truth compare(String operator, Range a, Range b) {
        return switch (operator) {
            case "<" -> decide(a.max < b.min, a.min >= b.max);
            case "<=" -> decide(a.max <= b.min, a.min > b.max);
            case ">" -> compare("<", b, a);
            case ">=" -> compare("<=", b, a);
            case "==" -> decide(a.isSingle() && a.equals(b), a.meet(b) == null);
            case "!=" -> compare("==", a, b).negate();
            default -> Truth.UNKNOWN;
        };
    }

    private static Truth decide(boolean isAlways, boolean isNever) {
        if (isAlways) {
            return Truth.YES;
        }
        return isNever ? Truth.NO : Truth.UNKNOWN;
    }

    /** What is left of these values if {@code this operator other} is true, or null if it cannot be. */
    @Nullable Range where(String operator, Range other) {
        return switch (operator) {
            case "<" -> other.max == Long.MIN_VALUE ? null : meet(new Range(Long.MIN_VALUE, other.max - 1));
            case "<=" -> meet(new Range(Long.MIN_VALUE, other.max));
            case ">" -> other.min == Long.MAX_VALUE ? null : meet(new Range(other.min + 1, Long.MAX_VALUE));
            case ">=" -> meet(new Range(other.min, Long.MAX_VALUE));
            case "==" -> meet(other);
            case "!=" -> without(other);
            default -> this;
        };
    }

    private @Nullable Range without(Range other) {
        if (!other.isSingle()) {
            return this;
        }
        if (isSingle()) {
            return min == other.min ? null : this;
        }
        if (min == other.min) {
            return new Range(min + 1, max);
        }
        return max == other.min ? new Range(min, max - 1) : this;
    }

    @Override
    public String toString() {
        return isSingle() ? String.valueOf(min) : min + ".." + max;
    }
}
