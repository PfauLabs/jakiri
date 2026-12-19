package demo;

public final class GrantsQuery extends BaseQuery {
    private final String projectId;
    private final String billingAccountId;
    private final ScopeFilter scope;

    public GrantsQuery(String tenantId, String projectId, String billingAccountId, ScopeFilter scope) {
        super(tenantId);
        this.projectId = projectId;
        this.billingAccountId = billingAccountId;
        this.scope = scope;
    }
}
