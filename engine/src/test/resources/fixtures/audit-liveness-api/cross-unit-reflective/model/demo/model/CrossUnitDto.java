package demo.model;

public final class CrossUnitDto {
    private final String name;
    private String deadField;

    public CrossUnitDto() {
        this.name = "";
    }

    public CrossUnitDto(String name) {
        this.name = name;
    }

    public CrossUnitDto(String name, int unused) {
        this.name = name;
    }

    public String name() {
        return name;
    }
}
