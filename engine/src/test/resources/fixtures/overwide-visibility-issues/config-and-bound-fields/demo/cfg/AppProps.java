package demo.cfg;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app")
public final class AppProps {
    private Pool pool = new Pool();

    public Pool getPool() {
        return pool;
    }

    public void setPool(Pool pool) {
        this.pool = pool;
    }

    public static final class Pool {
        private int size = 4;
        private boolean enabled = true;

        public Pool() {}

        public int getSize() {
            return size;
        }

        public void setSize(int size) {
            this.size = size;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public int internalHelper() {
            return size * 2;
        }
    }
}
