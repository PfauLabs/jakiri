package demo.app;

import demo.api.BaseService;
import demo.api.ExposedOuter;
import demo.api.Service;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        var service = new Service();
        var exposedMap = service.exposedTable();
        var nested = service.exposedNested();
        var sub = new CustomSub();
        System.out.println(service.run() + exposedMap.size() + nested.toString() + sub.useProtected());
    }

    private static final class CustomSub extends BaseService {
        int useProtected() {
            return protectedUsed().v();
        }
    }
}
