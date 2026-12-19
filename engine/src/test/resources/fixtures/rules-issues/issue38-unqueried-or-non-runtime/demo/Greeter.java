package demo;

class Greeter {
    void live() {
        System.out.println("ok");
    }

    @UnqueriedAction
    void unqueried() {}

    @ClassRetainedAction
    void classRetained() {}

    @DeadQueriedAction
    void deadQueried() {}
}
