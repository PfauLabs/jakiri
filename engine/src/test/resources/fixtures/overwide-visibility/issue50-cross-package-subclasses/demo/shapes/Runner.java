package demo.shapes;

public final class Runner {
    private Runner() {}

    public static int run() {
        InternalOp op = () -> 42;
        return op.apply();
    }
}
