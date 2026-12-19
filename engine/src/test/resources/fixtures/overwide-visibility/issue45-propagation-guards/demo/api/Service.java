package demo.api;

import java.util.List;
import java.util.Map;

public class Service {
    public int run() {
        return pkgHelper().v() + protectedUnused().v() + mid().leaf().v()
                + new DeadExposed(3).v()
                + new ExposedOuter.SiblingInternal(1).x();
    }

    // Package-private member must NEVER expose its signature types cross-package
    PkgOnly pkgHelper() {
        return new PkgOnly(1);
    }

    // Protected member never used or overridden cross-package must NOT expose its type
    protected UnusedProtectedType protectedUnused() {
        return new UnusedProtectedType(2);
    }

    // Dead public member must NOT expose its signature types
    public List<DeadExposed> deadMethod() {
        return List.of(new DeadExposed(3));
    }

    // Multi-hop narrowable chain: Service#mid -> Mid -> Mid#leaf -> Leaf
    public Mid mid() {
        return new Mid();
    }

    // Genuinely called cross-package -> must protect ExposedEntry and chained ExposedDetail
    public Map<String, ExposedEntry> exposedTable() {
        return Map.of("k", new ExposedEntry(new ExposedDetail(4)));
    }

    // Genuinely called cross-package -> must protect ExposedOuter.ExposedInner AND ExposedOuter
    public ExposedOuter.ExposedInner exposedNested() {
        return new ExposedOuter.ExposedInner(5);
    }
}
