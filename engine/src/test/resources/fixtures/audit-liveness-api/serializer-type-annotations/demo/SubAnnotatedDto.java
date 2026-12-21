package demo;

public final class SubAnnotatedDto extends BaseAnnotatedDto {
    private String code = "";

    public SubAnnotatedDto() {}

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public void deadHelper() {}
}
