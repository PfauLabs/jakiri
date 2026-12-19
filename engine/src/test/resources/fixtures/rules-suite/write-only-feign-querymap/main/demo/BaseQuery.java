package demo;

public class BaseQuery {
    private final String tenantId;

    protected BaseQuery(String tenantId) {
        this.tenantId = tenantId;
    }
}
