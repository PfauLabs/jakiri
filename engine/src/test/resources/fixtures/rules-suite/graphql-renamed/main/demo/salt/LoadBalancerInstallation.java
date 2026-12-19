package demo.salt;

import java.util.List;

public class LoadBalancerInstallation {
    private final List<Listener> listeners;

    public LoadBalancerInstallation(List<Listener> listeners) {
        this.listeners = listeners;
    }

    public List<Listener> getListeners() {
        return listeners;
    }

    public static class Listener {
        private final String name;
        private final Pool pool;

        public Listener(String name, Pool pool) {
            this.name = name;
            this.pool = pool;
        }

        public String getName() {
            return name;
        }

        public Pool getDefaultPool() {
            return pool;
        }

        public String getNeverInSchema() {
            return "unused";
        }
    }

    public static class Pool {
        private final String name;
        private final String monitor;

        public Pool(String name, String monitor) {
            this.name = name;
            this.monitor = monitor;
        }

        public String getName() {
            return name;
        }

        public String getHealthMonitor() {
            return monitor;
        }
    }
}
