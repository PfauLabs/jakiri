package demo.model;

public final class PlainDto {
    private final String value;

    public PlainDto() {
        this.value = "";
    }

    public PlainDto(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}
