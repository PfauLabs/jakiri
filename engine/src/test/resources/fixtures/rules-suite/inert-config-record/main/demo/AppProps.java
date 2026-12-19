package demo;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app")
record AppProps(String usedUrl, int deadTimeout) {}

class App {
    public static void main(String[] args) {
        var props = new AppProps("https://example.com", 30);
        System.out.println(props.usedUrl());
    }
}
