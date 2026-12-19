package demo.app;

import demo.proj.UserProjection;
import java.util.List;

public class UserApp {
    static List<UserProjection> findAll() {
        return List.of();
    }

    public static void main(String[] args) {
        System.out.println(findAll().size());
    }
}
