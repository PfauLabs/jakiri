package demo;

import org.springframework.context.*;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.event.TransactionalEventListener;

public class Main {
    interface Event {}

    record Paid(long id) {}

    record Sent(long id) {}

    record Closed(long id) implements Event {}

    record Refunded(long id) {}

    record Lost(long id) {}

    record Known(long id) {}

    record Made(long id) {}

    record Wrapped(long id) {}

    @Bean
    ApplicationListener<Made> made() {
        return e -> System.out.println(e);
    }

    @EventListener
    void on(PayloadApplicationEvent<Wrapped> event) {
        System.out.println(event);
    }

    static void publish(ApplicationEventPublisher publisher) {
        publisher.publishEvent(new Paid(1));
        publisher.publishEvent(new Sent(1));
        publisher.publishEvent(new Closed(1));
        publisher.publishEvent(new Refunded(1));
        var lost = new Lost(1);
        publisher.publishEvent(lost); // bad
        publisher.publishEvent(new Known(1));
        publisher.publishEvent(new Made(1));
        publisher.publishEvent(new Wrapped(1));
        publisher.publishEvent("text");
    }

    @EventListener
    void on(Paid event) {
        System.out.println(event);
    }

    @TransactionalEventListener
    void on(Sent event) {
        System.out.println(event);
    }

    @EventListener
    void on(Event event) {
        System.out.println(event);
    }

    @EventListener(Known.class)
    void onKnown() {
        System.out.println("known");
    }

    static class Refunds implements ApplicationListener<Refunded> {
        @Override
        public void onApplicationEvent(Refunded event) {
            System.out.println(event);
        }
    }

    public static void main(String[] args) {
        publish(System.out::println);
        System.out.println(new Refunds());
    }
}
