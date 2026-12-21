package demo.web;

public final class TaggedChild extends TaggedBase {
    private String tag = "";

    public String getTag() {
        return tag;
    }

    public void setTag(String tag) {
        this.tag = tag;
    }

    public String extraHelper() {
        return getBaseId() + ":" + tag;
    }
}
