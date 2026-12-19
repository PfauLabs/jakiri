package demo;

public class MixedAccessors {
    private final String defaultId;
    private final boolean isResolved;
    private final boolean hasProvider;
    private String tag;

    public MixedAccessors(String defaultId, boolean isResolved, boolean hasProvider) {
        if (defaultId == null) {
            throw new IllegalArgumentException();
        }
        this.defaultId = defaultId;
        this.isResolved = isResolved;
        this.hasProvider = hasProvider;
    }

    public String getDefaultId() {
        return defaultId;
    }

    public boolean isResolved() {
        return isResolved;
    }

    public boolean hasProvider() {
        return hasProvider;
    }

    void setTag(String tag) {
        this.tag = tag;
    }

    String getTag() {
        return tag;
    }
}
