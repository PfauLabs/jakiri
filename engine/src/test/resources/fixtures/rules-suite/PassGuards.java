package demo;

class Base {}

class Sub extends Base {}

class Inner {
    String base() {
        return "x";
    }
}

class Composite {
    private final Inner delegate = new Inner();
    private final int extra = 1;

    String base() {
        return delegate.base();
    }

    int extra() {
        return extra;
    }
}

public class PassGuards {
    static String handle(Base b) {
        return b.toString();
    }

    static String handleSub(Sub s) {
        return handle(s);
    }

    public static void main(String[] args) {
        System.out.println(handleSub(new Sub()) + new Composite().base() + new Composite().extra());
    }
}
