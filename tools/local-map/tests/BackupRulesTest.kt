import net.osmand.plus.weeklybackup.BackupRules

/** Weekly backup: when, and which files go. Compile with BackupRules.kt and run BackupRulesTestKt. It fails with an exception. */
fun main() {
	val day = 86_400_000L
	val now = 1000 * day
	check(BackupRules.isDue(0, 0, now)) { "Never made" }
	check(BackupRules.isDue(now - 7 * day, 0, now)) { "A week ago" }
	check(!BackupRules.isDue(now - 7 * day + 1, 0, now)) { "Less than a week ago" }
	check(!BackupRules.isDue(0, now - day + 1, now)) { "Failed less than a day ago" }
	check(BackupRules.isDue(0, now - day, now)) { "Failed yesterday" }
	check(BackupRules.isDue(now + 30 * day, now + 30 * day, now)) { "The clock was wrong" }

	var files = emptyList<String>()
	val deleted = ArrayList<String>()
	for (week in 1..10) {
		val (old, kept) = BackupRules.split(files + "week $week")
		deleted += old
		files = kept
	}
	check(files == listOf("week 7", "week 8", "week 9", "week 10")) { files }
	check(deleted == (1..6).map { "week $it" }) { deleted }
	println("Fine")
}
