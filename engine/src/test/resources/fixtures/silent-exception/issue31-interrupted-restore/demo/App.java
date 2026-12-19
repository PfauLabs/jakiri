package demo;

interface Replies {
    void interrupted();
}

public class App {
    private final Replies replies;

    App(Replies replies) {
        this.replies = replies;
    }

    void okRestoreAndReturnVoid() {
        try {
            Thread.sleep(10);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
    }

    boolean okRestoreAndReturnFalse() {
        try {
            Thread.sleep(10);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    String okRestoreAndReturnNull() {
        try {
            Thread.sleep(10);
            return "ok";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    void okRestoreAndBreak() {
        for (var i = 0; i < 3; i++) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    void okRestoreAndContinue() {
        for (var i = 0; i < 3; i++) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                java.lang.Thread.currentThread().interrupt();
                continue;
            }
        }
    }

    void badReturnVoidWithoutInterrupt() {
        try {
            Thread.sleep(10);
        } catch (InterruptedException e) {
            return;
        }
    }

    boolean badReturnFalseWithoutInterrupt() {
        try {
            Thread.sleep(10);
            return true;
        } catch (InterruptedException e) {
            return false;
        }
    }

    void badCollaboratorWithoutInterrupt() {
        try {
            Thread.sleep(10);
        } catch (InterruptedException e) {
            replies.interrupted();
            return;
        }
    }
}
