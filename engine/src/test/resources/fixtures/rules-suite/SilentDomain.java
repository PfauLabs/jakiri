package demo;

import java.nio.file.Files;
import java.nio.file.Path;

class CapacityException extends Exception {}

public class SilentDomain implements Cloneable {
    static boolean tryPublish() {
        try {
            if (System.nanoTime() == 0) {
                throw new CapacityException();
            }
            return true;
        } catch (CapacityException e) {
            return false;
        }
    }

    static boolean tryGenericBad() {
        try {
            return System.nanoTime() > 0;
        } catch (Exception e) {
            return false;
        }
    }

    static void removeTmp(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (Exception e) {
            System.err.println(e);
        }
    }

    @Override
    public Object clone() {
        try {
            return super.clone();
        } catch (CloneNotSupportedException e) {
            return null;
        }
    }

    public static void main(String[] args) {
        tryPublish();
        tryGenericBad();
        removeTmp(Path.of("x"));
        new SilentDomain().clone();
    }
}
