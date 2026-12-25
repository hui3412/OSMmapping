package net.osmand.plus.weeklybackup

/** When to make a backup and which files to delete. No Android in it; checked by tools/local-map/tests/BackupRulesTest.kt. */
object BackupRules {

	const val WEEK = 7 * 86_400_000L
	private const val DAY = 86_400_000L
	private const val KEEP = 4

	/** A week after the [last] one, but at most once a day when it doesn't work. 0 means never. */
	fun isDue(last: Long, tried: Long, now: Long) = now - last !in 0 until WEEK && now - tried !in 0 until DAY

	/** A file in the list: the day it was made and its address. Lists from before 5669 have only addresses. */
	fun entry(day: String, address: String) = "$day $address"

	fun address(entry: String) = entry.substringAfter(' ')

	/**
	 * The files to delete and the ones to keep, from a list with the newest at the end. Keeps the files of the last [KEEP]
	 * days with a backup, so that several on one day don't push out the older weeks.
	 */
	fun split(files: List<String>): Pair<List<String>, List<String>> {
		val days = files.map { it.substringBefore(' ') }.distinct().takeLast(KEEP).toSet()
		return files.partition { it.substringBefore(' ') !in days }
	}
}
