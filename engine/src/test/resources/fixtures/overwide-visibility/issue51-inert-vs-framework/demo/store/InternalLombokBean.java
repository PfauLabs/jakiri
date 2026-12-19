package demo.store;

import lombok.Getter;
import lombok.experimental.Accessors;
import lombok.extern.java.Log;

@Getter
@Accessors(fluent = true)
@Log
public final class InternalLombokBean {
    private final int value;

    public InternalLombokBean(int value) {
        this.value = value;
    }

    public int twice() {
        log.fine("twice");
        return value * 2;
    }
}
