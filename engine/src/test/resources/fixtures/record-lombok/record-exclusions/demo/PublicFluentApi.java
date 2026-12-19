package demo;

public final class PublicFluentApi {
    private final int x;

    public PublicFluentApi(int x) {
        this.x = x;
    }

    public int x() {
        return x;
    }
}
