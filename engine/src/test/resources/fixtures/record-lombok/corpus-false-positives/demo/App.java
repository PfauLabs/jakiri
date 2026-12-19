package demo;

import lombok.experimental.UtilityClass;

public class App {
    @UtilityClass
    private static final class NestedUtil {
        static int one() {
            return 1;
        }
    }

    public static void main(String[] args) {
        var m = new MixedAccessors("id", true, false);
        m.setTag("t");
        var ex = new DomainException();
        var ex2 = new DomainException("boom");
        var c = new CustomToString("/tmp");
        var tx = new TxHandle("ctx");
        System.out.println(NestedUtil.one()
                + m.getDefaultId()
                + m.isResolved()
                + m.hasProvider()
                + m.getTag()
                + ex
                + ex2
                + c
                + tx.getCtx());
    }
}
