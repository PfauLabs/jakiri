package demo.graphql;

public class Listener extends BaseListener {
    private final String name;
    private final Pool pool;
    private final boolean enabled;

    public Listener(String name, Pool pool, boolean enabled, String tag) {
        super(tag);
        this.name = name;
        this.pool = pool;
        this.enabled = enabled;
    }

    public String getName() {
        return name;
    }

    public Pool getDefaultPool() {
        return pool;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String getTrulyDeadGetter() {
        return "dead";
    }

    public record Pool(String name) {}
}
