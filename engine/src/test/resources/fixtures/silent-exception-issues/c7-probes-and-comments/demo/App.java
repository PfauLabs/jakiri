package demo;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.channels.ClosedSelectorException;
import java.nio.channels.Selector;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.WatchService;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

public final class App {
    private static void ioWork() throws IOException {
        throw new IOException("io");
    }

    // --- Clean cases (C7a + C7b + C7c) ---

    Path okInvalidPathGlobal(String raw) {
        try {
            return Path.of(raw);
        } catch (InvalidPathException e) {
            return null;
        }
    }

    String okMissingResourceGlobal(ResourceBundle bundle, String key) {
        try {
            return bundle.getString(key);
        } catch (MissingResourceException e) {
            return null;
        }
    }

    Object okClosedWatchServiceGlobal(WatchService ws) {
        try {
            return ws.poll();
        } catch (ClosedWatchServiceException e) {
            return null;
        }
    }

    int okClosedSelectorGlobal(Selector selector) throws IOException {
        try {
            return selector.selectNow();
        } catch (ClosedSelectorException e) {
            return 0;
        }
    }

    boolean isHostResolvableOk(String host) {
        try {
            return InetAddress.getByName(host) != null;
        } catch (UnknownHostException e) {
            return false;
        }
    }

    boolean hasExactDivisionOk(int a, int b) {
        try {
            return Math.floorDivExact(a, b) >= 0;
        } catch (ArithmeticException e) {
            return false;
        }
    }

    boolean hasValidArgOk(String raw) {
        try {
            if (raw.isEmpty()) {
                throw new IllegalArgumentException();
            }
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    boolean okInvertedParseProbeReturn(String arg) {
        try {
            Long.decode(arg);
            return false;
        } catch (NumberFormatException e) {
        }
        return true;
    }

    void okInvertedParseProbeBreak(String[] args) {
        for (var arg : args) {
            try {
                Path.of(arg);
                break;
            } catch (InvalidPathException e) {
            }
        }
    }

    void okTrailingLineComment(String raw) {
        try {
            Long.decode(raw);
        } catch (Exception e) {} // intentional no-op
    }

    void okTrailingBlockComment(String raw) {
        try {
            Long.decode(raw);
        } catch (Exception e) {} /* expected fallback */
    }

    // --- Flagged cases ---

    InetAddress badUnknownHostOutsideProbe(String host) {
        try {
            return InetAddress.getByName(host);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    int badArithmeticOutsideProbe(int a, int b) {
        try {
            return a / b;
        } catch (ArithmeticException e) {
            return 0;
        }
    }

    boolean hasRemoteDataBad() {
        try {
            ioWork();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    void badInvertedParseWithoutAbruptExit(String arg) {
        try {
            Long.decode(arg);
        } catch (NumberFormatException e) {
        }
    }

    boolean badInvertedBroadExceptionWithReturn(String arg) {
        try {
            Long.decode(arg);
            return false;
        } catch (Exception e) {
        }
        return true;
    }

    void badTrailingTodoComment(String raw) {
        try {
            Long.decode(raw);
        } catch (Exception e) {} // TODO handle error
    }

    void badNextLineComment(String raw) {
        try {
            Long.decode(raw);
        } catch (Exception e) {}
        // comment on next line must not exempt empty catch
    }
}
