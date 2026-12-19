package demo;

import feign.QueryMap;
import org.springframework.cloud.openfeign.SpringQueryMap;

public interface GrantsApi {
    String getUserGrants(@QueryMap GrantsQuery query);

    String list(@SpringQueryMap SpringFilter filter);
}
