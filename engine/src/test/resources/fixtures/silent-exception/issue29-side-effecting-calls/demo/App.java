package demo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

class NotFoundException extends Exception {}

interface Replies {
    void notFound(String name);
}

interface Callback {
    void onError(String reason);
}

interface HttpContext {
    HttpContext status(int code);

    void send(String body);

    ResponseWriter response();
}

interface ResponseWriter {
    void sendNotFound(String name);
}

final class Metrics {
    static void increment(String name) {}
}

public class App {
    private final Replies replies;

    App(Replies replies) {
        this.replies = replies;
    }

    private void recordNotFound(String name) {}

    private String lookup(String name) throws NotFoundException {
        if (name == null) {
            throw new NotFoundException();
        }
        return name;
    }

    // --- Clean cases (observable side-effecting calls before fallback return) ---

    void okFieldCollaboratorVoidReturn(String name) {
        try {
            lookup(name);
        } catch (NotFoundException e) {
            replies.notFound(name);
            return;
        }
    }

    boolean okParamCallbackFalseReturn(String name, Callback callback) {
        try {
            lookup(name);
            return true;
        } catch (NotFoundException e) {
            callback.onError("missing: " + name);
            return false;
        }
    }

    String okThisMethodNullReturn(String name) {
        try {
            return lookup(name);
        } catch (NotFoundException e) {
            recordNotFound(name);
            return null;
        }
    }

    List<String> okStaticCollaboratorEmptyListReturn(String name) {
        try {
            return List.of(lookup(name));
        } catch (NotFoundException e) {
            Metrics.increment("not_found");
            return Collections.emptyList();
        }
    }

    void okChainedContextCall(String name, HttpContext ctx) {
        try {
            lookup(name);
        } catch (NotFoundException e) {
            ctx.status(404).send(name);
            return;
        }
    }

    void okNestedControlFlowCall(String name, boolean notify) {
        try {
            lookup(name);
        } catch (NotFoundException e) {
            if (notify) {
                replies.notFound(name);
            }
            return;
        }
    }

    void okDerivedLocalCollaboratorCall(String name, HttpContext ctx) {
        try {
            lookup(name);
        } catch (NotFoundException e) {
            var writer = ctx.response();
            writer.sendNotFound(name);
            return;
        }
    }

    // --- Flagged cases (truly silent fallback returns) ---

    void badBareVoidReturn(String name) {
        try {
            lookup(name);
        } catch (NotFoundException e) {
            return;
        }
    }

    boolean badBareFalseReturn(String name) {
        try {
            lookup(name);
            return true;
        } catch (NotFoundException e) {
            return false;
        }
    }

    List<String> badBareListOfReturn(String name) {
        try {
            return List.of(lookup(name));
        } catch (NotFoundException e) {
            return List.of();
        }
    }

    List<String> badBareCollectionsEmptyListReturn(String name) {
        try {
            return List.of(lookup(name));
        } catch (NotFoundException e) {
            return Collections.emptyList();
        }
    }

    Optional<String> badBareOptionalEmptyReturn(String name) {
        try {
            return Optional.of(lookup(name));
        } catch (NotFoundException e) {
            return Optional.empty();
        }
    }

    String badPrintStackTraceThenNull(String name) {
        try {
            return lookup(name);
        } catch (NotFoundException e) {
            e.printStackTrace();
            return null;
        }
    }

    boolean badSystemErrThenFalse(String name) {
        try {
            lookup(name);
            return true;
        } catch (NotFoundException e) {
            System.err.println("missing");
            return false;
        }
    }

    String badPureGetterNoOpThenNull(String name) {
        try {
            return lookup(name);
        } catch (NotFoundException e) {
            e.getMessage();
            return null;
        }
    }

    String badPureJdkFactoryNoOpThenNull(String name) {
        try {
            return lookup(name);
        } catch (NotFoundException e) {
            Collections.emptyList();
            return null;
        }
    }

    String badPureLocalContainerThenNull(String name) {
        try {
            return lookup(name);
        } catch (NotFoundException e) {
            var list = new ArrayList<String>();
            list.add(name);
            return null;
        }
    }

    String badUnusedExceptionMessageLocalThenNull(String name) {
        try {
            return lookup(name);
        } catch (NotFoundException e) {
            var msg = e.getMessage();
            return null;
        }
    }
}
