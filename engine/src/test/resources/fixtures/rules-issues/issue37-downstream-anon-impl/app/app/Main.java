package app;

import adapter.ItemService;
import core.AbstractCodec;
import core.ItemMapper;

public class Main {
    public static void main(String[] args) {
        var service = new ItemService(
                new ItemMapper() {
                    @Override
                    public String toDomain(String raw) {
                        return raw.trim();
                    }

                    @Override
                    public String toDto(String domain) {
                        return domain.toUpperCase();
                    }
                },
                new AbstractCodec() {
                    @Override
                    public String encode(String value) {
                        return value;
                    }

                    @Override
                    public String decode(String value) {
                        return value;
                    }
                });
        System.out.println(service.roundTrip("item"));
    }
}
