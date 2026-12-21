package demo;

public class NonFinalPublishedApi {
    private final int x;

    public NonFinalPublishedApi(int x) {
        this.x = x;
    }

    public int x() {
        return x;
    }
}
