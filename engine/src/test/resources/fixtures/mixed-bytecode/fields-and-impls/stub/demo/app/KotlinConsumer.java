package demo.app;

import demo.bridge.BridgeProps;
import demo.bridge.BridgeState;
import demo.bridge.JavaPort;
import demo.bridge.MultiPort;

public final class KotlinConsumer implements MultiPort {
    @Override
    public void a() {}

    @Override
    public void b() {}

    public static int consume(BridgeProps props, BridgeState state) {
        MultiPort p = new JavaPort();
        p.a();
        p.b();
        state.record(1);
        return props.usedByKotlin().length() + state.readByKotlin;
    }
}
