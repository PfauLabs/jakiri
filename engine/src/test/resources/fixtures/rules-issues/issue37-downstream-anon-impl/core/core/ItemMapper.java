package core;

public interface ItemMapper {
    String toDomain(String raw);

    String toDto(String domain);
}
