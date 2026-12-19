package demo;

interface MyContract {
    void remove();

    void limit();

    void sync();
}

public class FakePrecision implements MyContract {
    @Override
    public void remove() {
        throw new UnsupportedOperationException();
    }

    @Override
    public void limit() {
        throw new UnsupportedOperationException("TODO");
    }

    @Override
    public void sync() {
        /* TODO implement */
    }

    void ownStub() {
        throw new UnsupportedOperationException();
    }

    public static void main(String[] args) {
        var f = new FakePrecision();
        f.remove();
        f.limit();
        f.sync();
        f.ownStub();
    }
}
