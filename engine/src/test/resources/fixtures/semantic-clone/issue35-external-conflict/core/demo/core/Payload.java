package demo.core;

public record Payload(String text) {
    public Payload copy() {
        return new Payload(text);
    }
}
