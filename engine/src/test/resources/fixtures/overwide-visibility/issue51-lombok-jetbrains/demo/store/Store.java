package demo.store;

public final class Store {
    private final Formatter formatter = new Formatter();

    public String describe(String[] args) {
        return formatter.plain(args)
                + formatter.lombokNonNull(args)
                + formatter.jetbrainsNotNull(args);
    }
}
