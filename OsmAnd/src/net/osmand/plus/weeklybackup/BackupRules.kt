package net.osmand.plus.weeklybackup

/** When to make a backup and which files to delete. No Android in it; checked by tools/local-map/tests/BackupRulesTest.kt. */
object BackupRules {

	const val WEEK = 7 * 86_400_000L
	private const val DAY = 86_400_000L
	private const val KEEP = 4

	/** A week after the [last] one, but at most once a day when it doesn't work. 0 means never. */
	fun isDue(last: Long, tried: Long, now: Long) = now - last !in 0 until WEEK && now - tried !in 0 until DAY

	/** The files to delete and the ones to keep, from a list with the newest at the end. */
	fun split(files: List<String>): Pair<List<String>, List<String>> = files.dropLast(KEEP) to files.takeLast(KEEP)
}
