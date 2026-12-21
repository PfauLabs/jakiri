package demo;

import java.io.IOException;

public final class ThrowsCtors {
    public static final class ThrowingRequired {
        private final String path;

        public ThrowingRequired(String path) throws IOException {
            this.path = path;
        }

        public String path() {
            return path;
        }
    }

    public static final class ThrowingNoArg {
        private int n;

        public ThrowingNoArg() throws IOException {}

        public ThrowingNoArg(int n) {
            this.n = n;
        }

        public int value() {
            return n;
        }
    }

    public static final class PlainNoArgWithThrowingOverload {
        private int n;

        public PlainNoArgWithThrowingOverload() {}

        public PlainNoArgWithThrowingOverload(int n) throws IOException {
            this.n = n;
        }

        public int value() {
            return n;
        }
    }

    public static final class ThrowingUtil {
        private ThrowingUtil() throws IOException {}

        public static int one() {
            return 1;
        }
    }

    public static void main(String[] args) throws IOException {
        var tr = new ThrowingRequired("/tmp");
        var tn1 = new ThrowingNoArg();
        var tn2 = new ThrowingNoArg(2);
        var pn1 = new PlainNoArgWithThrowingOverload();
        var pn2 = new PlainNoArgWithThrowingOverload(3);
        System.out.println(tr.path() + tn1.value() + tn2.value() + pn1.value() + pn2.value() + ThrowingUtil.one());
    }
}
