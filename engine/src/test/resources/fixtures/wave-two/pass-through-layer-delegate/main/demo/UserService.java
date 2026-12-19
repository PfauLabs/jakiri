package demo;

class UserService {
    private final UserRepo repo;

    UserService(UserRepo repo) {
        this.repo = repo;
    }

    String find(long id) {
        return repo.find(id);
    }

    void save(String name) {
        repo.save(name);
    }

    void remove(long id) {
        repo.remove(id);
    }

    public static void main(String[] args) {
        var s = new UserService(new UserRepo());
        s.find(1L);
        s.save("a");
        s.remove(1L);
    }
}
