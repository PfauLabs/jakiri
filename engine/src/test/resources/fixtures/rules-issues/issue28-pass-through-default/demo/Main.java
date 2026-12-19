package demo;

public class Main {
    public static void main(String[] args) {
        Loadable a = new EagerCache();
        Loadable b = new LazyCache();
        a.start();
        b.start();
        Stoppable s = new Stoppable() {
            @Override
            public void stop() {
                System.out.println("custom stop");
            }

            @Override
            public void unload() {}
        };
        s.stop();
        Plain p = new Plain() {
            @Override
            public void exec() {
                System.out.println("exec");
            }
        };
        p.run();
    }
}
