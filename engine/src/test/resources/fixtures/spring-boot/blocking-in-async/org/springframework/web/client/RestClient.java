package org.springframework.web.client;

import java.util.function.Function;

public interface RestClient {
    RequestHeadersSpec get();

    interface RequestHeadersSpec {
        RequestHeadersSpec uri(String uri);

        <T> T exchange(Function<Object, T> handler);
    }
}
