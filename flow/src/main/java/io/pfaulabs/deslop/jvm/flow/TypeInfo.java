package io.pfaulabs.deslop.jvm.flow;

import java.util.List;

/**
 * A class of the program or of a library.
 *
 * @param supertypes the direct ones, the superclass first
 * @param file where the program declares it, or an empty string for a class of a library
 */
public record TypeInfo(String name, List<String> supertypes, boolean isInterface, String file) {
    public TypeInfo {
        supertypes = List.copyOf(supertypes);
    }

    public boolean isInProgram() {
        return !file.isEmpty();
    }
}
