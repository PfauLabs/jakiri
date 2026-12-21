package org.springframework.http;

public final class ResponseEntity<T> {
    private final T body;

    private ResponseEntity(T body) {
        this.body = body;
    }

    public static <T> ResponseEntity<T> ok(T body) {
        return new ResponseEntity<>(body);
    }

    public T getBody() {
        return body;
    }
}
