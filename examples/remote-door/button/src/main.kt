import compukter.io.IOException
import compukter.network.Messages
import compukter.redstone.Redstone

fun main() {
    println("Button ready")
    while (true) {
        Redstone.left.awaitAtLeast(1)
        try {
            Messages.send("porch/door", "open")
            println("Queued")
        } catch (failure: IOException) {
            println("No confirmation")
        }
        Redstone.left.await(0)
    }
}
