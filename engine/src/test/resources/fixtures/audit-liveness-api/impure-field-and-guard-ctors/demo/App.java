package demo;

public final class App {
    private static final long IMPURE_DEAD = System.nanoTime();
    private static final int PURE_DEAD = 42;

    public static void main(String[] args) {
        System.out.println(PkgThrowGuard.add(1, 2)
                + ProtThrowGuard.mul(2, 3)
                + PublicThrowCtor.val()
                + SoloNonThrowing.val()
                + new MultiCtor(5).value());
    }
}
