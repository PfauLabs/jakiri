package demo;

import java.util.logging.Logger;

public class Form {
    private static final Logger log = Logger.getLogger(Form.class.getName());
    private String name;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public void ping() {
        log.info(name);
    }
}
