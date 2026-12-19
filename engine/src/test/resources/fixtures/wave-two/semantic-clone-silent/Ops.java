package demo;

public class Ops {
    static int helperA(int x) {
        return x + 1;
    }

    static int helperB(int x) {
        return x + 2;
    }

    static int callA(int a) {
        var t = helperA(a);
        var u = t * 2;
        return u + 3;
    }

    static int callB(int b) {
        var t = helperB(b);
        var u = t * 2;
        return u + 3;
    }

    static int pos(int a) {
        var x = +a;
        var y = x * 2;
        var z = y + 1;
        return z;
    }

    static int neg(int b) {
        var x = -b;
        var y = x * 2;
        var z = y + 1;
        return z;
    }

    static int tiny1(int a) {
        return a + 1;
    }

    static int tiny2(int b) {
        return b + 1;
    }

    public static void main(String[] args) {
        System.out.println(callA(1) + callB(2) + pos(3) + neg(4) + tiny1(5) + tiny2(6));
    }
}
