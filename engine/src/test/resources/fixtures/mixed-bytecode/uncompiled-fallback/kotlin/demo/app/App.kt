package demo.app

import demo.bridge.ConsoleNotifier
import demo.bridge.Notifier

fun main() {
    val notifier: Notifier = ConsoleNotifier()
    notifier.send("hello")
}
