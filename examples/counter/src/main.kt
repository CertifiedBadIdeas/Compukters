import compukter.display.TextDisplay
import compukter.peripheral.Side
import compukter.redstone.Redstone

fun main(args: Array<String>) {
    val screen = if (args.size == 0) TextDisplay.at(Side.right) else TextDisplay.named(args[0])
    var count = 0
    screen.clear()
    screen.writeAt(1, 2, "Button presses")
    screen.writeAt(1, 5, "0")
    println("Counter ready")
    while (true) {
        Redstone.left.awaitAtLeast(1)
        count++
        screen.writeAt(1, 5, count.toString())
        Redstone.left.await(0)
    }
}
