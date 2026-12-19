package demo;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Retention(RetentionPolicy.RUNTIME)
@interface InternalEndpoint {}

@Retention(RetentionPolicy.RUNTIME)
@interface CustomBind {}

@Retention(RetentionPolicy.RUNTIME)
@interface Nullable {}

@InternalEndpoint
class CustomService {
    void serve() {}
}

@Deprecated
@Nullable
class TrulyDead {}

class UnreferencedWithBind {
    @CustomBind
    private String unused;
}

class LiveBean {
    @CustomBind
    private String bound;

    LiveBean(String bound) {
        this.bound = bound;
    }
}

public class App {
    public static void main(String[] args) {
        System.out.println(new LiveBean("x").getClass().getName());
    }
}
