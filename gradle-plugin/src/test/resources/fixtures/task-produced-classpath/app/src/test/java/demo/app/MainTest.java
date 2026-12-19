package demo.app;

import demo.testvendor.TestHelper;

public final class MainTest {
    public void smoke() {
        System.out.println(TestHelper.tag(Main.class.getSimpleName()));
    }
}
