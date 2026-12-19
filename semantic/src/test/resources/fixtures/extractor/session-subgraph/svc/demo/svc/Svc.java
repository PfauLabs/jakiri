package demo.svc;

import demo.core.Core;

public class Svc {
    public String call(Core c) {
        return c.name();
    }
}
