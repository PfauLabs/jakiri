package demo.core;

public final class Envelope {
    private Payload payload;

    public Envelope(Payload payload) {
        this.payload = payload;
    }

    public Payload payload() {
        return payload;
    }

    public void replace(Payload payload) {
        this.payload = payload;
    }
}
