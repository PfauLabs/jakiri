package demo.web;

import com.fasterxml.jackson.annotation.JsonTypeInfo;

@JsonTypeInfo
public abstract class TaggedBase {
    private String baseId = "";

    public String getBaseId() {
        return baseId;
    }

    public void setBaseId(String baseId) {
        this.baseId = baseId;
    }
}
