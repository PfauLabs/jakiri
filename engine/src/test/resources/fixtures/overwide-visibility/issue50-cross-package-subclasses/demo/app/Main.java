package demo.app;

import demo.shapes.CrossBase;
import demo.shapes.CrossInterface;
import demo.shapes.CrossUnit;
import demo.shapes.Runner;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        CrossBase sub = new CrossBase() {
            @Override
            public int v() {
                return 1;
            }
        };
        CrossInterface impl = () -> 2;
        System.out.println(sub.v() + impl.v() + CrossUnit.ONE.v() + Runner.run());
    }
}
