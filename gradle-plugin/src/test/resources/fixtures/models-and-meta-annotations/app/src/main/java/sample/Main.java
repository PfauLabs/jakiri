package sample;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.PARAMETER, ElementType.ANNOTATION_TYPE})
@interface InternalQuery {}

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
@InternalQuery
@interface WrappedQuery {}

class Filter {
    private String status;

    Filter(String status) {
        this.status = status;
    }
}

public class Main {
    public static void main(String[] args) {
        send(new Filter("OK"));
    }

    static void send(@WrappedQuery Filter f) {
        System.out.println(f.getClass().getName());
    }
}
