package net.osmand.plus.update

import org.json.JSONObject
import java.io.IOException

/** The published version and the pieces it is made of. Written by tools/local-map/updater/make_update.py. */
class UpdateManifest private constructor(val text: String, json: JSONObject) {

	class Pack(val path: String, val size: Long)
	class Chunk(val sha: String, val length: Int, val pack: Int, val offset: Long, val stored: Int, val deflated: Boolean)
	class Entry(val name: String, val method: Int, val crc: Long, val size: Long, val stored: Long)

	/** A chunk at [offset] in the data of zip entry [entry]. Glue starts at [offset] from that entry's header instead. */
	class Segment(val chunk: Int, val entry: Int, val glue: Boolean, val offset: Long)

	val packageName: String = json.getString("package")
	val versionCode = json.getInt("versionCode")
	val size = json.getLong("size")
	val sha: String = json.getString("sha256")
	val certificates: Set<String> = json.getJSONArray("certs").let { list -> (0 until list.length()).map { list.getString(it) }.toSet() }

	val packs = json.getJSONArray("packs").let { list ->
		List(list.length()) { i -> list.getJSONArray(i).let { Pack(it.getString(0), it.getLong(1)) } }
	}
	val chunks = json.getJSONArray("chunks").let { list ->
		List(list.length()) { i ->
			list.getJSONArray(i).let { Chunk(it.getString(0), it.getInt(1), it.getInt(2), it.getLong(3), it.getInt(4), it.getInt(5) != 0) }
		}
	}
	val entries = json.getJSONArray("entries").let { list ->
		List(list.length()) { i ->
			list.getJSONArray(i).let { Entry(it.getString(0), it.getInt(1), it.getLong(2), it.getLong(3), it.getLong(4)) }
		}
	}
	val segments = json.getJSONArray("segments").let { list ->
		List(list.length()) { i ->
			list.getJSONArray(i).let {
				val glue = it.getInt(1) < 0
				if (glue) Segment(it.getInt(0), it.getInt(2), true, it.getLong(3))
				else Segment(it.getInt(0), it.getInt(1), false, it.getLong(2))
			}
		}
	}

	/** The rest of the code relies on these; chunk names are also used as file names. */
	private fun check() {
		val hash = Regex("[0-9a-f]{64}")
		val path = Regex("data/[0-9a-f]+\\.bin")
		val fine = hash.matches(sha) && certificates.isNotEmpty() && packs.all { path.matches(it.path) }
				&& chunks.all {
					hash.matches(it.sha) && it.length in 1..MAX_CHUNK && it.stored in 1..MAX_CHUNK && it.pack in packs.indices
							&& it.offset >= 0 && it.offset + it.stored <= packs[it.pack].size && (it.deflated || it.stored == it.length)
				}
				&& segments.all { it.chunk in chunks.indices && it.entry in entries.indices }
				&& segments.sumOf { chunks[it.chunk].length.toLong() } == size
		if (!fine) throw IOException("The update list is damaged")
	}

	companion object {
		private const val MAX_CHUNK = 64 shl 20

		@Throws(IOException::class)
		fun parse(text: String): UpdateManifest {
			try {
				val json = JSONObject(text)
				if (json.getInt("format") != 1) throw IOException("Unknown update format")
				return UpdateManifest(text, json).apply { check() }
			} catch (e: org.json.JSONException) {
				throw IOException("The update list cannot be read", e)
			}
		}
	}
}
