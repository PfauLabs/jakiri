package other;

import demo.Greeter;

class GreeterTest {
    void capturesDelivery() {
        var g = new Greeter() {
            @Override
            public void deliver(String text) {
                if (text.isEmpty()) {
                    throw new AssertionError();
                }
            }
        };
        g.greet();
    }
}
