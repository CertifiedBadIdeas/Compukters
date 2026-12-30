import compukter.concurrent.Tasks
import compukter.network.Messages
import compukter.redstone.Redstone

fun main() {
    Redstone.right.set(0)
    val door = Messages.open("door")
    println("Gate ready")
    while (true) {
        val message = door.receive()
        if (message.isText && message.text() == "open") {
            Redstone.right.set(15)
            Tasks.sleepTicks(60)
            Redstone.right.set(0)
        }
    }
}
