package io.pfaulabs.deslop.jvm.flow;

import java.util.List;

/** A method of a library that the program calls, and the exceptions that it declares. */
public record LibraryMethod(String key, List<String> thrown) {
    public LibraryMethod {
        thrown = List.copyOf(thrown);
    }
}
