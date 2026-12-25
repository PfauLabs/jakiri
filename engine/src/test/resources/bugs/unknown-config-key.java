package demo;

import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;

public final class Main {
    @ConfigurationProperties(prefix = "app.mail")
    static final class MailProperties {
        private String host = "";
        private int retryCount;
        private Map<String, String> headers = Map.of();
        private Limits limits = new Limits();

        void setHost(String host) { this.host = host; }
        void setRetryCount(int retryCount) { this.retryCount = retryCount; }
        void setHeaders(Map<String, String> headers) { this.headers = headers; }
        void setLimits(Limits limits) { this.limits = limits; }

        String text() { return host + retryCount + headers + limits.perHour; }
    }

    static final class Limits {
        private int perHour;

        void setPerHour(int perHour) { this.perHour = perHour; }
    }

    @javax.annotation.processing.Generated("a tool")
    @ConfigurationProperties("app.mail.archive")
    static final class ArchiveProperties {
        private int days;

        void setDays(int days) { this.days = days; }
    }

    /** Spring Boot reads the other settings. */
    @ConfigurationProperties("spring.mail")
    static final class SenderProperties {
        private String nickname = "";

        void setNickname(String nickname) { this.nickname = nickname; }
    }

    @ConfigurationProperties("app.jobs")
    record JobProperties(Duration pause, List<String> names) {}

    @Value("${app.mail.sender}")
    private String sender = "";

    record Footer(@Value("${app.mail.footer-text}") String text) {
        static String of(@Value("${app.mail.imprint}") String imprint) { return imprint; }
    }

    public static void main(String[] args) {
        System.out.println(new MailProperties().text() + new JobProperties(Duration.ZERO, List.of()) + new Main().sender + new Footer(Footer.of("")));
    }
}
// file: application.yml
spring:
  mail:
    nickname: Demo
    host: smtp.example.com
server:
  port: 8080
app:
  mail:
    host: localhost # the server
    retry-cuont: 3 # bad
    retryCount: 3
    sender: me@example.com
    footer-text: bye
    archive:
      days: 3
    imprint: me
    headers:
      X-Anything: "yes: it's fine"
    limits:
      per-hour: 10
      per-day: 100 # bad
  jobs:
    names:
      - first
      - second
    pause: 5s
    text: | # bad
      pause: this is only text
    # jakiri-ignore[unknown-config-key]: read by the agent
    agent:
      port: 1
  other:
    nobody: knows
// file: application-prod.properties
app.mail.host=mail.example.com
app.mail.retry-cuont=5
app.mail.limits.perHour=1000
app.jobs.delay=1s # bad
