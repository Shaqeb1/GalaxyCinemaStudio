package studio.galaxy.testing

object Fixtures {
    fun timestamps(count: Int, fps: Int = 30) = List(count) { it * 1_000_000L / fps }
    val ranges = listOf(15..30, 60..60)
}
