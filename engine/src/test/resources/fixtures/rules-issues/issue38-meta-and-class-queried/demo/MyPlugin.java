package demo;

@Plugin
class MyPlugin {
    MyPlugin() {}

    @GreetingAction
    void onStart() {
        System.out.println("started");
    }

    void neverCalled() {}
}
