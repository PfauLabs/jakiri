package demo;

import lombok.Builder;
import lombok.Data;
import lombok.extern.java.Log;

@Log
@Data
@Builder
public class CleanLombokBean {
    private String a;
    private int b;

    public void trace() {
        log.info(a + b);
    }
}
