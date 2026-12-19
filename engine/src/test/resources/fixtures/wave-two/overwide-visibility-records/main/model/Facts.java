package model;

public final class Facts {
    public enum Mode {
        FAST,
        SAFE
    }

    public record Detail(boolean flag, Mode mode) {}

    public record Item(Detail detail) {}
}
