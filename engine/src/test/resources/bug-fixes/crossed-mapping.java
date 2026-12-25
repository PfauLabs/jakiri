package demo;

public final class Main {
    static class Address {
        private String street = "a";
        private String city = "b";
        private String zip = "c";

        public String getStreet() {
            return street;
        }

        public String getCity() {
            return city;
        }

        public String getZip() {
            return zip;
        }
    }

    static class AddressDto {
        private String text = "";

        public void setStreet(String street) {
            text += street;
        }

        public void setCity(String city) {
            text += city;
        }

        public void setZip(String zip) {
            text += zip;
        }

        public void setLabel(String label) {
            text += label;
        }
    }

    static AddressDto map(Address address) {
        var dto = new AddressDto();
        dto.setStreet(address.getStreet());
        dto.setCity(address.getStreet());
        dto.setZip(address.getZip());
        return dto;
    }

    /** The source has no label. */
    static AddressDto labelled(Address address) {
        var dto = new AddressDto();
        dto.setStreet(address.getStreet());
        dto.setCity(address.getCity());
        dto.setZip(address.getZip());
        dto.setLabel(address.getStreet());
        return dto;
    }

    public static void main(String[] args) {
        System.out.println(map(new Address()).text + labelled(new Address()).text);
    }
}
// fixed:
package demo;

public final class Main {
    static class Address {
        private String street = "a";
        private String city = "b";
        private String zip = "c";

        public String getStreet() {
            return street;
        }

        public String getCity() {
            return city;
        }

        public String getZip() {
            return zip;
        }
    }

    static class AddressDto {
        private String text = "";

        public void setStreet(String street) {
            text += street;
        }

        public void setCity(String city) {
            text += city;
        }

        public void setZip(String zip) {
            text += zip;
        }

        public void setLabel(String label) {
            text += label;
        }
    }

    static AddressDto map(Address address) {
        var dto = new AddressDto();
        dto.setStreet(address.getStreet());
        dto.setCity(address.getCity());
        dto.setZip(address.getZip());
        return dto;
    }

    /** The source has no label. */
    static AddressDto labelled(Address address) {
        var dto = new AddressDto();
        dto.setStreet(address.getStreet());
        dto.setCity(address.getCity());
        dto.setZip(address.getZip());
        dto.setLabel(address.getStreet());
        return dto;
    }

    public static void main(String[] args) {
        System.out.println(map(new Address()).text + labelled(new Address()).text);
    }
}
