package demo;

public final class SealedAndPadding {
    sealed interface SealedApi permits SealedApiImpl {
        int a();

        int b();
    }

    static final class SealedApiImpl implements SealedApi {
        @Override
        public int a() {
            return 1;
        }

        @Override
        public int b() {
            return 2;
        }
    }

    sealed abstract static class SealedBase permits SealedBaseImpl {
        abstract int compute();
    }

    static final class SealedBaseImpl extends SealedBase {
        @Override
        int compute() {
            return 3;
        }
    }

    abstract static class DirectPadBase {
        long p01, p02, p03, p04;
    }

    static final class DirectPadLeaf extends DirectPadBase {
        int val() {
            return 4;
        }
    }

    abstract static class SuperPadBase {
        long pad0, pad1, pad2, pad3;
    }

    abstract static class MidFields extends SuperPadBase {
        long idx;
    }

    static final class PlainLeaf extends MidFields {
        long readIdx() {
            return idx;
        }
    }

    abstract static class PlainBase {
        long idx;
    }

    static final class PaddedLeaf extends PlainBase {
        long padding0, padding1, padding2, padding3;

        long readIdx() {
            return idx;
        }
    }

    interface SingleInterface {
        int a();

        int b();
    }

    static final class SingleInterfaceImpl implements SingleInterface {
        @Override
        public int a() {
            return 1;
        }

        @Override
        public int b() {
            return 2;
        }
    }

    abstract static class SingleAbstract {
        abstract int compute();
    }

    static final class SingleAbstractImpl extends SingleAbstract {
        @Override
        int compute() {
            return 5;
        }
    }

    public static void main(String[] args) {
        SealedApi s1 = new SealedApiImpl();
        SealedBase s2 = new SealedBaseImpl();
        DirectPadBase p1 = new DirectPadLeaf();
        MidFields p2 = new PlainLeaf();
        PlainBase p3 = new PaddedLeaf();
        SingleInterface si = new SingleInterfaceImpl();
        SingleAbstract sa = new SingleAbstractImpl();
        System.out.println(s1.a()
                + s1.b()
                + s2.compute()
                + ((DirectPadLeaf) p1).val()
                + ((PlainLeaf) p2).readIdx()
                + ((PaddedLeaf) p3).readIdx()
                + si.a()
                + si.b()
                + sa.compute());
    }
}
