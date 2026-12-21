package demo;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public final class AnnotatedDto {
    private static final String DEAD_STATIC = "x";
    private String name = "";

    public AnnotatedDto() {}

    public String getName() {
        return name;
    }

    public boolean isActive() {
        return !name.isEmpty();
    }

    public void setName(String name) {
        this.name = name;
    }

    public String arbitraryDead() {
        return "dead";
    }
}
