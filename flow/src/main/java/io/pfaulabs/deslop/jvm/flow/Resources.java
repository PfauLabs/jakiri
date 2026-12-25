package io.pfaulabs.deslop.jvm.flow;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/** Objects that somebody has to close, and what the program does with them. */
@RequiredArgsConstructor
public final class Resources {
    /**
     * A resource that a method opens and then loses.
     *
     * @param opened the call that opens it, in this method
     * @param type what it is
     * @param failure the call whose exception skips the {@code close()}, or null if there is no {@code close()}
     * @param through the methods of the program that hand it on, from the one called to the one that opens it
     */
    public record Leak(
            Instruction opened, String type, @Nullable Instruction failure, List<Method> through) {}

    /** Types whose objects hold a file, a connection or a thread. */
    private static final Set<String> TYPES = Set.of(
            "java.io.FileInputStream",
            "java.io.FileOutputStream",
            "java.io.FileReader",
            "java.io.FileWriter",
            "java.io.RandomAccessFile",
            "java.net.DatagramSocket",
            "java.net.ServerSocket",
            "java.net.Socket",
            "java.net.URLClassLoader",
            "java.util.concurrent.ForkJoinPool",
            "java.util.concurrent.ScheduledThreadPoolExecutor",
            "java.util.concurrent.ThreadPoolExecutor",
            "java.util.jar.JarFile",
            "java.util.zip.ZipFile");

    /** Methods of libraries that open something, by the start of their keys. */
    private static final String CONNECTION = "java.sql.Connection#";

    private static final List<String> OPENERS = List.of(
            "java.nio.file.Files#newInputStream(",
            "java.nio.file.Files#newOutputStream(",
            "java.nio.file.Files#newBufferedReader(",
            "java.nio.file.Files#newBufferedWriter(",
            "java.nio.file.Files#newByteChannel(",
            "java.nio.file.Files#newDirectoryStream(",
            "java.nio.file.Files#lines(",
            "java.nio.file.Files#list(",
            "java.nio.file.Files#walk(",
            "java.nio.file.Files#find(",
            "java.nio.file.FileSystems#newFileSystem(",
            "java.nio.channels.FileChannel#open(",
            "java.nio.channels.SocketChannel#open(",
            "java.nio.channels.ServerSocketChannel#open(",
            "java.net.URL#openStream(",
            "java.sql.DriverManager#getConnection(",
            "javax.sql.DataSource#getConnection(",
            "java.sql.Connection#prepareStatement(",
            "java.sql.Connection#createStatement(",
            "java.sql.Connection#prepareCall(",
            "java.util.concurrent.Executors#new");

    /** Classes that take a resource over and close it with themselves. */
    private static final List<String> WRAPPERS =
            List.of("java.io.", "java.util.zip.", "java.util.jar.", "java.util.Scanner", "java.nio.channels.Channels");

    /** What these return closes the object that they were called on. */
    private static final Set<String> VIEWS = Set.of(
            "java.io.FileInputStream#getChannel()",
            "java.io.FileOutputStream#getChannel()",
            "java.io.RandomAccessFile#getChannel()",
            "java.net.Socket#getInputStream()",
            "java.net.Socket#getOutputStream()");

    /** Methods of these packages read or write what they are given and leave it open. */
    private static final List<String> USERS =
            List.of("java.io.", "java.lang.", "java.nio.", "java.security.", "java.util.Properties#", "javax.imageio.");

    /** Owns the thread pool that it gets. */
    private static final String CHANNEL_GROUP = "java.nio.channels.AsynchronousChannelGroup#";

    private static final Set<String> CLOSERS = Set.of("close", "shutdown", "shutdownNow", "closeQuietly");
    private static final int MAX_DEPTH = 4;

    private final FlowProgram program;
    private final Functions functions;
    private final Exceptions exceptions;
    /** Whether a method keeps or closes what it gets for a parameter. */
    private final Map<String, Boolean> takesOver = new HashMap<>();

    private final Map<String, List<Method>> openers = new HashMap<>();

    /** The resources that the method opens and neither closes nor hands to anyone who could. */
    public List<Leak> leaks(Method method) {
        var leaks = new ArrayList<Leak>();
        for (var index = 0; index < method.code().size(); index++) {
            var i = method.code().get(index);
            var through = i.to() == Instruction.NONE ? null : openedBy(method, i, 0);
            if (through == null) {
                continue;
            }
            if (!isTakenOver(method, i.to(), 0)) {
                leaks.add(new Leak(i, i.type(), null, through));
                continue;
            }
            var failure = failureBeforeClose(method, index);
            if (failure != null) {
                leaks.add(new Leak(i, i.type(), failure, through));
            }
        }
        return leaks;
    }

    /**
     * A call that can fail while the resource is open so that the exception leaves the method without closing it, or null.
     * Only a resource that the method itself closes counts, since anyone else who has it may close it later.
     */
    private @Nullable Instruction failureBeforeClose(Method method, int opened) {
        var code = method.code();
        var aliases = aliases(method, code.get(opened).to());
        var isClosedHere = false;
        for (var i : code) {
            if (i.args().stream().anyMatch(aliases::contains)) {
                var isClose = CLOSERS.contains(i.name()) && i.isCall();
                isClosedHere |= isClose;
                if (!isClose && isKept(i, aliases)) {
                    return null;
                }
            }
        }
        if (!isClosedHere) {
            return null;
        }
        var seen = new boolean[code.size()];
        var pending = new ArrayDeque<Integer>();
        pending.add(opened + 1);
        while (!pending.isEmpty()) {
            int index = pending.remove();
            if (index >= code.size() || seen[index]) {
                continue;
            }
            seen[index] = true;
            var i = code.get(index);
            var isClose = i.isCall() && CLOSERS.contains(i.name()) && !i.args().isEmpty() && aliases.contains(i.arg(0));
            if (isClose) {
                continue;
            }
            // A wrapper such as `JarInputStream` that fails at its first byte is not worth a second `try`.
            var isWrapper = isWrapping(i) && i.args().stream().anyMatch(aliases::contains);
            if (!isWrapper && mayFail(i)) {
                var handlers = method.handlersAt(index);
                if (handlers.isEmpty()) {
                    return i;
                }
                handlers.forEach(r -> pending.add(r.handler()));
            }
            if (i.target() != Instruction.NONE) {
                pending.add(i.target());
            }
            if (i.fallsThrough()) {
                pending.add(index + 1);
            }
        }
        return null;
    }

    /** Whether something outside of the program can make the call fail. */
    private boolean mayFail(Instruction i) {
        // A `close()` hardly ever fails.
        if ((!i.isCall() && i.op() != Op.NEW) || CLOSERS.contains(i.name())) {
            return false;
        }
        var library = program.targets(i).isEmpty() ? program.libraryMethod(i.symbol()) : null;
        if (library != null) {
            return library.thrown().stream().anyMatch(Exceptions::isFromOutside);
        }
        return program.fewTargets(i).stream()
                .flatMap(target -> exceptions.of(target).stream())
                .anyMatch(e -> Exceptions.isFromOutside(e.type())
                        || e.causes().stream().anyMatch(Exceptions::isFromOutside));
    }

    /** The registers that hold the object, or one that closes it with itself. */
    private static Set<Integer> aliases(Method method, int register) {
        var aliases = new TreeSet<Integer>(Set.of(register));
        for (var isChanged = true; isChanged; ) {
            isChanged = false;
            for (var i : method.code()) {
                var isAlias = (i.op() == Op.MOVE || i.op() == Op.CAST || isWrapping(i))
                        && i.args().stream().anyMatch(aliases::contains);
                if (isAlias || (i.isCall() && !i.args().isEmpty() && returnsItself(i, aliases))) {
                    isChanged |= aliases.add(i.to());
                }
            }
        }
        return aliases;
    }

    /** Whether the instruction gives the object to someone who may close it later. */
    private boolean isKept(Instruction i, Set<Integer> aliases) {
        return switch (i.op()) {
            case RETURN, SET_FIELD, SET_ELEMENT, THROW, LAMBDA, METHOD_REFERENCE -> true;
            case NEW, CALL, CALL_EXACT, CALL_STATIC -> !isWrapping(i) && isTakenBy(i, aliases, 0);
            default -> false;
        };
    }

    /** The methods between a call and what opens a resource, or null if the call opens none. */
    private @Nullable List<Method> openedBy(Method in, Instruction i, int depth) {
        if (i.op() == Op.NEW) {
            return TYPES.contains(i.type()) ? List.of() : null;
        }
        if (!i.isCall() || i.isImplicit()) {
            return null;
        }
        if (OPENERS.stream().anyMatch(i.symbol()::startsWith)) {
            return i.symbol().startsWith(CONNECTION) && isConnectionClosed(in, i) ? null : List.of();
        }
        var targets = program.allTargets(i);
        if (targets.size() != 1 || depth > MAX_DEPTH) {
            return null;
        }
        var target = targets.get(0);
        var known = openers.get(target.key());
        if (known != null) {
            return known.isEmpty() ? null : known;
        }
        openers.put(target.key(), List.of());
        var found = openedAndReturned(target, depth);
        openers.put(target.key(), found);
        return found.isEmpty() ? null : found;
    }

    /**
     * Whether the statement goes with its connection: one that the method opens itself, or one that a library gives to a
     * function and takes back after it.
     */
    private boolean isConnectionClosed(Method method, Instruction statement) {
        var connection = statement.arg(0);
        return (method.isFunction() && method.parameters().contains(connection))
                || functions.origins(method, connection).stream().anyMatch(o -> openedBy(method, o, 1) != null);
    }

    /** The way to the resource that a method opens and returns, or an empty list. */
    private List<Method> openedAndReturned(Method method, int depth) {
        for (var i : method.code()) {
            if (i.op() != Op.RETURN || i.args().isEmpty()) {
                continue;
            }
            for (var origin : unwrapped(method, i.arg(0))) {
                var further = openedBy(method, origin, depth + 1);
                if (further != null) {
                    var way = new ArrayList<Method>();
                    way.add(method);
                    way.addAll(further);
                    return List.copyOf(way);
                }
            }
        }
        return List.of();
    }

    /** Where the object in a register comes from, or the one inside if it closes that with itself. */
    private List<Instruction> unwrapped(Method method, int register) {
        var found = new ArrayList<Instruction>();
        var pending = new ArrayDeque<Integer>(List.of(register));
        for (var steps = 0; steps < MAX_DEPTH && !pending.isEmpty(); steps++) {
            for (var origin : functions.origins(method, pending.remove())) {
                found.add(origin);
                if (isWrapping(origin)) {
                    pending.addAll(origin.args());
                }
            }
        }
        return found;
    }

    /** Whether someone closes the object in the register or keeps it for later. */
    private boolean isTakenOver(Method method, int register, int depth) {
        var aliases = new TreeSet<Integer>(Set.of(register));
        for (var isChanged = true; isChanged; ) {
            isChanged = false;
            for (var i : method.code()) {
                if (i.args().stream().noneMatch(aliases::contains)) {
                    continue;
                }
                switch (i.op()) {
                    case MOVE, CAST -> isChanged |= aliases.add(i.to());
                    case RETURN, SET_FIELD, SET_ELEMENT, THROW, LAMBDA, METHOD_REFERENCE -> {
                        return true;
                    }
                    case NEW, CALL, CALL_EXACT, CALL_STATIC -> {
                        if (isWrapping(i)) {
                            isChanged |= aliases.add(i.to());
                        } else if (isTakenBy(i, aliases, depth)) {
                            return true;
                        } else if (returnsItself(i, aliases)) {
                            isChanged |= aliases.add(i.to());
                        }
                    }
                    default -> {
                        // Looks at it at most.
                    }
                }
            }
        }
        return false;
    }

    private static boolean isWrapping(Instruction i) {
        return (i.op() == Op.NEW || i.op() == Op.CALL_STATIC)
                && WRAPPERS.stream().anyMatch(i.symbol()::startsWith);
    }

    /** Whether a call on the object itself gives it back, as the steps of a stream do. */
    private static boolean returnsItself(Instruction i, Set<Integer> aliases) {
        if (VIEWS.contains(i.symbol())) {
            return aliases.contains(i.arg(0));
        }
        return i.op() == Op.CALL
                && aliases.contains(i.arg(0))
                && i.symbol().startsWith("java.util.stream.")
                && i.type().equals("java.util.stream.Stream");
    }

    private boolean isTakenBy(Instruction call, Set<Integer> aliases, int depth) {
        if (CLOSERS.contains(call.name())) {
            return true;
        }
        var targets = program.targets(call);
        for (var position = 0; position < call.args().size(); position++) {
            if (!aliases.contains(call.arg(position))) {
                continue;
            }
            var isReceiver = position == 0 && (call.op() == Op.CALL || call.op() == Op.CALL_EXACT);
            if (targets.isEmpty()) {
                // A superclass keeps what its constructor gets, and libraries differ in whether they close an argument.
                var isUser = USERS.stream().anyMatch(call.symbol()::startsWith)
                        && !call.symbol().contains("#<init>")
                        && !call.symbol().startsWith(CHANNEL_GROUP);
                if (!isReceiver && !isUser) {
                    return true;
                }
                continue;
            }
            if (program.allTargets(call).isEmpty() || depth > MAX_DEPTH) {
                return true;
            }
            for (var target : targets) {
                var parameter = call.op() == Op.NEW ? position + 1 : position;
                if (parameter >= target.parameters().size() || takesOver(target, parameter, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean takesOver(Method method, int parameter, int depth) {
        var key = method.key() + " " + parameter;
        var known = takesOver.get(key);
        if (known != null) {
            return known;
        }
        // Until it is known, a method that calls itself is trusted.
        takesOver.put(key, true);
        var result = isTakenOver(method, method.parameters().get(parameter), depth);
        takesOver.put(key, result);
        return result;
    }
}
