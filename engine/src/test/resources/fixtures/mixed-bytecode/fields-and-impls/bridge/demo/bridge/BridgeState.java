package demo.bridge;

public final class BridgeState {
    public int readByKotlin;
    private int neverRead;

    public void record(int v) {
        this.readByKotlin = v;
        this.neverRead = v;
    }
}
