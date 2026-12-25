package demo;

public final class Main {
    static final class User {
        private String name = "n", mail = "m", phone = "p", city = "c", street = "s", role = "r";
        private int visits;

        String getName() { return name; }
        String getMail() { return mail; }
        String getPhone() { return phone; }
        String getCity() { return city; }
        String getStreet() { return street; }
        String getRole() { return role; }
        int getVisits() { return visits; }
        String getZone() { return city.trim(); }
    }

    static final class UserDto {
        private String name, mail, phone, city, street, role;
        private long visits;

        void setName(String v) { name = v; }
        void setMail(String v) { mail = v; }
        void setPhone(String v) { phone = v; }
        void setCity(String v) { city = v; }
        void setStreet(String v) { street = v; }
        void setRole(String v) { role = v; }
        void setVisits(long v) { visits = v; }
        void setZone(String v) { city = v; }

        @Override public String toString() {
            return name + mail + phone + city + street + role + visits;
        }
    }

    static UserDto map(User user) { // bad
        var dto = new UserDto();
        dto.setName(user.getName());
        dto.setMail(user.getMail());
        dto.setPhone(user.getPhone());
        dto.setCity(user.getCity());
        dto.setStreet(user.getStreet());
        return dto;
    }

    static UserDto mapAll(User user) {
        var dto = new UserDto();
        dto.setName(user.getName());
        dto.setMail(user.getMail());
        dto.setPhone(user.getPhone());
        dto.setCity(user.getCity());
        dto.setStreet(user.getStreet());
        dto.setRole("[" + user.getRole() + "]");
        return dto;
    }

    static UserDto mapForCaller(User user) {
        var dto = new UserDto();
        dto.setName(user.getName());
        dto.setMail(user.getMail());
        dto.setPhone(user.getPhone());
        dto.setCity(user.getCity());
        dto.setStreet(user.getStreet());
        return dto;
    }

    static UserDto address(User user) {
        var dto = new UserDto();
        dto.setCity(user.getCity());
        dto.setStreet(user.getStreet());
        return dto;
    }

    static final class Request {
        private final int a, b, c, d, e, retries;

        private Request(Builder b) {
            this.a = b.a;
            this.b = b.b;
            this.c = b.c;
            this.d = b.d;
            this.e = b.e;
            this.retries = b.retries;
        }

        int a() { return a; }
        int b() { return b; }
        int c() { return c; }
        int d() { return d; }
        int e() { return e; }
        int retries() { return retries; }

        Builder mutate() { // bad
            return new Builder().a(a).b(b()).c(this.c).d(d).e(e);
        }
    }

    static final class Builder {
        private int a, b, c, d, e, retries;

        Builder a(int v) { a = v; return this; }
        Builder b(int v) { b = v; return this; }
        Builder c(int v) { c = v; return this; }
        Builder d(int v) { d = v; return this; }
        Builder e(int v) { e = v; return this; }
        Builder retries(int v) { retries = v; return this; }
        Request build() { return new Request(this); }
    }

    public static void main(String[] args) {
        var user = new User();
        var dto = mapForCaller(user);
        dto.setRole("guest");
        System.out.println(map(user) + "" + mapAll(user) + dto + address(user));
        System.out.println(new Builder().retries(3).build().mutate().build().retries());
    }
}
