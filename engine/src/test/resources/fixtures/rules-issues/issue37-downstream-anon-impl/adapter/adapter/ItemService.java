package adapter;

import core.AbstractCodec;
import core.ItemMapper;

public class ItemService {
    private final ItemMapper mapper;
    private final AbstractCodec codec;

    public ItemService(ItemMapper mapper, AbstractCodec codec) {
        this.mapper = mapper;
        this.codec = codec;
    }

    public String roundTrip(String raw) {
        return codec.decode(codec.encode(mapper.toDto(mapper.toDomain(raw))));
    }
}
