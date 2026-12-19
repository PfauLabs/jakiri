package demo;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;

@ConfigurationProperties(prefix = "app.chat")
public class SpringGuards {
    private boolean enabled;

    public static class Nested {
        private String model;

        public void setModel(String m) {
            this.model = m;
        }

        public String getModel() {
            return model;
        }
    }

    private Nested nested = new Nested();

    public Nested getNested() {
        return nested;
    }

    static String make() {
        return "ok";
    }

    @Bean
    @ConditionalOnProperty(prefix = "app.chat", name = "enabled", havingValue = "true")
    String chatBean() {
        return make();
    }

    public static void main(String[] args) {
        var g = new SpringGuards();
        System.out.println(g.getNested().getModel() + g.chatBean());
    }
}
