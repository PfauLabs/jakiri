package demo;

import java.io.IOException;

public final class App {
    public static void main(String[] args) throws IOException {
        var nf = new NonFinalPublishedApi(1);
        var f = new FinalPublishedApi(2);
        var arr = new ArrayFieldCarrier(new byte[] {1, 2});
        var tc = new ThrowsCtorCarrier(3);
        System.out.println(nf.x() + f.x() + arr.bytes().length + tc.x());
    }
}
