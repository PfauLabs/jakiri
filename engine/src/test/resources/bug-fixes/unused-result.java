package demo;

public final class Main {
    record Price(int cents) {
        Price plus(Price other) {
            return new Price(cents + other.cents);
        }
    }

    public static void main(String[] args) throws Exception {
        var sum = new Price(1);
        sum.plus(new Price(2));
        System.out.println(sum);
    }
}
// fixed:
package demo;

public final class Main {
    record Price(int cents) {
        Price plus(Price other) {
            return new Price(cents + other.cents);
        }
    }

    public static void main(String[] args) throws Exception {
        var sum = new Price(1);
        sum = sum.plus(new Price(2));
        System.out.println(sum);
    }
}
