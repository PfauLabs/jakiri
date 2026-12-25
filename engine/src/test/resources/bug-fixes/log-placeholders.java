package demo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Main {
    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    static void run(double share, String name) {
        LOG.info("got {:.2f} of {}", share, name);
        LOG.info("done", name);
    }

    public static void main(String[] args) throws Exception {
        run(1, "a");
    }
}
// fixed:
package demo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Main {
    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    static void run(double share, String name) {
        LOG.info("got {} of {}", share, name);
        LOG.info("done {}", name);
    }

    public static void main(String[] args) throws Exception {
        run(1, "a");
    }
}
