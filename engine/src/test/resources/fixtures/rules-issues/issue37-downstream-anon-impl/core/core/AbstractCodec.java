package core;

public abstract class AbstractCodec {
    public abstract String encode(String value);

    public abstract String decode(String value);
}
