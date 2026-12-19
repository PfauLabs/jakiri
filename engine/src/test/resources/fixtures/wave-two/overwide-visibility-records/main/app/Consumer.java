package app;

import model.Facts;

public class Consumer {
    public static void main(String[] args) {
        var item = new Facts.Item(new Facts.Detail(true, Facts.Mode.FAST));
        System.out.println(item.detail().flag() + ":" + item.detail().mode().name());
    }
}
