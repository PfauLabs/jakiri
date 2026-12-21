package demo;

public final class FinalPublishedApi {
    private final int x;

    public FinalPublishedApi(int x) {
        this.x = x;
    }

    public int x() {
        return x;
    }
}
