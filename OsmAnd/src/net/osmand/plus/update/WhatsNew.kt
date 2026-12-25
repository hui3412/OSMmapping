package net.osmand.plus.update

/** res/raw/whats_new.txt: a line with a version number, newest first, then one line for each change. No Android in it. */
object WhatsNew {

	class Release(val version: Int, val changes: List<String>)

	/** The versions after [installed], so all that is new when some were skipped. */
	fun read(lines: List<String>, installed: Int = 0): List<Release> {
		val result = ArrayList<Release>()
		var changes = ArrayList<String>()
		for (line in lines.map { it.trim() }) {
			if (line.isEmpty() || line.startsWith("#")) continue
			val version = line.toIntOrNull()
			if (version == null) changes.add(line)
			else changes = ArrayList<String>().also { result.add(Release(version, it)) }
		}
		return result.filter { it.version > installed }
	}
}
