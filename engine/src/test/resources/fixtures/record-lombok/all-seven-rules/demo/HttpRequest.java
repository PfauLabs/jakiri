package demo;

public final class HttpRequest {
    private final String url;
    private final int timeout;

    private HttpRequest(String url, int timeout) {
        this.url = url;
        this.timeout = timeout;
    }

    public String describe() {
        return url + ":" + timeout;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String url;
        private int timeout;

        public Builder url(String url) {
            this.url = url;
            return this;
        }

        public Builder timeout(int timeout) {
            this.timeout = timeout;
            return this;
        }

        public HttpRequest build() {
            return new HttpRequest(url, timeout);
        }
    }
}
