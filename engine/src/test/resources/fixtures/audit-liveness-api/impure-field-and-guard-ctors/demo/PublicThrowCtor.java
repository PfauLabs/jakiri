package demo;

public final class PublicThrowCtor {
    public PublicThrowCtor() {
        throw new UnsupportedOperationException("public guard");
    }

    static int val() {
        return 1;
    }
}
