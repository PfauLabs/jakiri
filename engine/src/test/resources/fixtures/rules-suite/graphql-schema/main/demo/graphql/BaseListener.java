package demo.graphql;

public abstract class BaseListener {
    private final String tag;

    protected BaseListener(String tag) {
        this.tag = tag;
    }

    public String getInheritedTag() {
        return tag;
    }
}
