package demo;

class DomainEx extends RuntimeException {
    DomainEx(Throwable t) {
        super(t);
    }

    DomainEx(String m) {
        super(m);
    }
}

public class WrapHelper {
    static RuntimeException wrap(Throwable t) {
        return new IllegalStateException("wrapped", t);
    }

    static String format(Throwable t) {
        return "err: " + t.getMessage();
    }

    static void okWrap() {
        try {
            Integer.parseInt("x");
        } catch (NumberFormatException e) {
            throw new DomainEx(wrap(e));
        }
    }

    static void badWrap() {
        try {
            Integer.parseInt("x");
        } catch (NumberFormatException e) {
            throw new DomainEx(format(e));
        }
    }

    public static void main(String[] args) {
        okWrap();
        badWrap();
    }
}
