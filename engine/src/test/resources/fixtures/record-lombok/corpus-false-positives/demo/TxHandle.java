package demo;

public class TxHandle {
    private final Object ctx;

    public TxHandle(Object ctx) {
        this.ctx = ctx;
    }

    public Object getCtx() {
        return ctx;
    }
}
