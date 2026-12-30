import compukter.redstone.Redstone

fun main() {
    Redstone.right.set(0)
    println("Door ready")
    while (true) {
        Redstone.left.awaitAtLeast(1)
        Redstone.right.set(15)
        Redstone.left.await(0)
        Redstone.right.set(0)
    }
}
