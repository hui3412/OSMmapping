import net.osmand.plus.update.WhatsNew
import java.io.File

/** The list of changes, also after skipping versions. Compile with WhatsNew.kt and run WhatsNewTestKt. It fails with an exception. */
fun main() {
	val lines = "# Notes\n5670\nA\n B \n\n5669\nC\n5668\nD\nE".lines()
	fun read(installed: Int) = WhatsNew.read(lines, installed).map { it.version to it.changes }
	check(read(0) == listOf(5670 to listOf("A", "B"), 5669 to listOf("C"), 5668 to listOf("D", "E"))) { read(0) }
	check(read(5668) == listOf(5670 to listOf("A", "B"), 5669 to listOf("C"))) { "Skipped one" }
	check(read(5670).isEmpty()) { "Nothing new" }
	check(WhatsNew.read(emptyList()).isEmpty()) { "Empty" }

	val real = WhatsNew.read(File("OsmAnd/res/raw/whats_new.txt").readLines())
	check(real.isNotEmpty() && real.all { it.changes.isNotEmpty() }) { "A version without changes" }
	check(real.map { it.version } == real.map { it.version }.sortedDescending()) { "Not newest first" }
	println("Fine")
}
