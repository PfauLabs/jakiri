package demo;

class SessionClient {
    void open(String user) {
        checkQuota(user);
    }

    private void checkQuota(String user) {
        throw new IllegalStateException("rate limited for " + user);
    }
}
