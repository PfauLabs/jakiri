package demo;

import org.springframework.web.bind.annotation.RestController;

@RestController
public class ItemController {
    private final ItemService items;

    public ItemController(ItemService items) {
        this.items = items;
    }

    public String get(long id) {
        return items.load(id, "u");
    }
}
