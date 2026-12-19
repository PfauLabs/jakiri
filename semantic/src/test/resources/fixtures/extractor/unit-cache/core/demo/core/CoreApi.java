package demo.core;

import java.io.IOException;

public record CoreApi(String label) {
    // jakiri:ignore unused-method - kept for test
    @SuppressWarnings("unchecked")
    public String format(int x) {
        try {
            if (x < 0) {
                throw new IOException("bad input");
            }
            return label;
        } catch (IOException e) {
            if (e.getMessage().contains("bad")) {
                return "fallback";
            }
            throw new IllegalStateException("fail");
        }
    }
}
