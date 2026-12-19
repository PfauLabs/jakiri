package org.springframework.jdbc.core.simple;

import java.util.List;

public interface JdbcClient {
    StatementSpec sql(String sql);

    interface StatementSpec {
        <T> MappedQuerySpec<T> query(Class<T> type);

        int update();
    }

    interface MappedQuerySpec<T> {
        List<T> list();
    }
}
