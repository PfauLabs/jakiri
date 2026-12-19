package demo;

public class App {
    private int trulyWriteOnly;

    public static void main(String[] args) {
        var app = new App();
        app.trulyWriteOnly = 42;
        GrantsApi api = null;
        var q = new GrantsQuery("t1", "p1", null, new ScopeFilter("prod"));
        var f = new SpringFilter(10);
        System.out.println(api + ":" + q + ":" + f);
    }
}
