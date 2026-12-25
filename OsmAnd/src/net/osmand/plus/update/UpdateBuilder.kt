package net.osmand.plus.update

import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** Where the published files come from. */
fun interface UpdateServer {
	/** The bytes [from] until [to] of a file. Throws [UpdateGone] when the file is no longer there. */
	@Throws(IOException::class)
	fun open(path: String, from: Long, to: Long): InputStream
}

/** A newer version has replaced the one being downloaded. */
class UpdateGone : IOException("No longer published")

class UpdateCancelled : IOException("Cancelled")

/** What arrived is not what was published, even after asking again. */
class UpdateDamaged(message: String) : IOException(message)

/**
 * Puts the new APK together from the installed one and the pieces that are missing. Every piece is compared by its sha256,
 * and so is the finished file. Downloaded pieces are kept in [folder], so a later try carries on from there.
 * No Android in it; checked by tools/local-map/tests/UpdateTest.kt.
 */
class UpdateBuilder(private val manifest: UpdateManifest, installed: File, private val folder: File,
	private val cancelled: () -> Boolean = { false }) : Closeable {

	private val apk = OldApk(installed)
	private val chunks = manifest.chunks

	/** Position of each chunk in the installed APK, or one of the two below. */
	private val place = LongArray(chunks.size) { MISSING }

	/** One request to the server, for one or more missing chunks that lie close together. */
	private class Request(val pack: Int, val from: Long, var to: Long, val chunks: MutableList<Int>)

	/** A file in the installed APK that may contain these pieces. */
	private class Candidate(val old: OldApk.Entry, val pieces: List<UpdateManifest.Segment>)

	private fun requests(): List<Request> {
		val result = ArrayList<Request>()
		for (index in chunks.indices.filter { place[it] == MISSING }.sortedWith(compareBy({ chunks[it].pack }, { chunks[it].offset }))) {
			val chunk = chunks[index]
			val end = chunk.offset + chunk.stored
			val last = result.lastOrNull()
			if (last != null && last.pack == chunk.pack && chunk.offset - last.to <= GAP && end - last.from <= REQUEST) {
				last.to = maxOf(last.to, end)
				last.chunks.add(index)
			} else {
				result.add(Request(chunk.pack, chunk.offset, end, mutableListOf(index)))
			}
		}
		return result
	}

	/** Bytes that still have to be downloaded. */
	val downloadSize get() = requests().sumOf { it.to - it.from }

	/** Room those bytes need on the phone until the update is put together. */
	val roomNeeded get() = chunks.indices.filter { place[it] == MISSING }.sumOf { chunks[it].length.toLong() }

	/**
	 * Finds the pieces that are already on the phone. With [quick], files whose checksum and size have not changed count as
	 * the same without reading them, which is enough to tell the size of the download.
	 */
	fun match(quick: Boolean = false, progress: (Long, Long) -> Unit = { _, _ -> }) {
		val known = folder.list()?.toHashSet() ?: emptySet<String>()
		for (index in chunks.indices) {
			if (chunks[index].sha in known && (quick || loadPart(index) != null)) place[index] = PART
		}
		val byName = apk.entries.associateBy { it.name }
		val byContent = apk.entries.groupBy { it.crc to it.size }
		val pieces = manifest.segments.filter { !it.glue }.groupBy { it.entry }

		val same = ArrayList<Candidate>()
		val changed = ArrayList<Candidate>()
		val packed = ArrayList<Candidate>()
		for ((number, list) in pieces) {
			val entry = manifest.entries[number]
			// The checksum only suggests where to look, sha256 decides
			val equal = byContent[entry.crc to entry.size].orEmpty().sortedByDescending { it.name == entry.name }
			val direct = equal.find { it.method == entry.method && it.stored == entry.stored }
			val deflated = if (entry.method == 0) equal.find { it.method == 8 } else null
			val named = byName[entry.name]
			when {
				direct != null -> same.add(Candidate(direct, list))
				deflated != null -> packed.add(Candidate(deflated, list))
				// A changed big file can still share whole chunks with its old self
				named != null && named.method == entry.method && list.size > 1 -> changed.add(Candidate(named, list))
			}
		}

		val total = (same + changed + packed).sumOf { one -> one.pieces.sumOf { chunks[it.chunk].length.toLong() } }
		var done = 0L
		fun step(piece: UpdateManifest.Segment) {
			done += chunks[piece.chunk].length
			progress(done, total)
		}
		for ((position, candidate) in (same + changed).withIndex()) {
			val trusted = quick && position < same.size
			val start = apk.content(candidate.old)
			for (piece in candidate.pieces) {
				if (piece.offset + chunks[piece.chunk].length <= candidate.old.stored) compare(piece.chunk, start + piece.offset, trusted)
				step(piece)
			}
		}
		for (candidate in packed) {
			if (quick) candidate.pieces.forEach { if (place[it.chunk] == MISSING) place[it.chunk] = PART }
			else unpack(candidate, ::step)
		}
		for (piece in manifest.segments) {
			val old = if (piece.glue) byName[manifest.entries[piece.entry].name] else null
			if (old != null && chunks[piece.chunk].length >= 1024) compare(piece.chunk, old.header + piece.offset, false)
		}
	}

	private fun compare(index: Int, from: Long, trusted: Boolean) {
		val chunk = chunks[index]
		stopIfCancelled()
		if (place[index] != MISSING || from < 0 || from + chunk.length > apk.directory) return
		if (!trusted) {
			val bytes = ByteArray(chunk.length)
			apk.read(from, bytes, chunk.length)
			if (sha(bytes) != chunk.sha) return
		}
		place[index] = from
	}

	/** A file that is stored as it is in the new APK, but compressed in the installed one. */
	private fun unpack(candidate: Candidate, step: (UpdateManifest.Segment) -> Unit) {
		val inflater = Inflater(true)
		try {
			val input = DataInputStream(InflaterInputStream(apk.stream(candidate.old), inflater, BUFFER))
			for (piece in candidate.pieces.sortedBy { it.offset }) {
				stopIfCancelled()
				val bytes = ByteArray(chunks[piece.chunk].length)
				input.readFully(bytes)
				if (place[piece.chunk] == MISSING && sha(bytes) == chunks[piece.chunk].sha) savePart(piece.chunk, bytes)
				step(piece)
			}
		} catch (e: java.util.zip.ZipException) {
			// Damaged: it is downloaded instead
		} catch (e: EOFException) {
			// The same
		} finally {
			inflater.end()
		}
	}

	/**
	 * Gets the missing pieces. [before] is called before each request and may throw to stop. After a lost connection it waits
	 * [pause] ms, longer each time, and gives up when nothing arrived [TRIES] times in a row.
	 */
	fun download(server: UpdateServer, pause: Long = 1000, before: () -> Unit = {}, progress: (Long, Long) -> Unit = { _, _ -> }) {
		val requests = requests()
		val total = requests.sumOf { it.to - it.from }
		var finished = 0L
		for (request in requests) {
			var position = request.from
			var failures = 0
			while (request.chunks.isNotEmpty()) {
				stopIfCancelled()
				before()
				val got = request.chunks.size
				try {
					server.open(manifest.packs[request.pack].path, position, request.to).use { stream ->
						while (request.chunks.isNotEmpty()) {
							val index = request.chunks.first()
							val chunk = chunks[index]
							val reached = position
							val report = { count: Long -> progress(finished + reached - request.from + count, total) }
							val skipped = chunk.offset - position
							read(stream, ByteArray(skipped.toInt()), report)
							val stored = ByteArray(chunk.stored)
							read(stream, stored) { report(skipped + it) }
							val bytes = if (chunk.deflated) inflate(stored, chunk.length) else stored
							if (bytes == null || sha(bytes) != chunk.sha) throw UpdateDamaged("A downloaded part is damaged")
							savePart(index, bytes)
							position = chunk.offset + chunk.stored
							request.chunks.removeAt(0)
						}
					}
				} catch (e: UpdateGone) {
					throw e
				} catch (e: UpdateCancelled) {
					throw e
				} catch (e: IOException) {
					stopIfCancelled()
					if (request.chunks.size < got) failures = 0
					failures++
					// Asking again and again does not repair a damaged file
					if (failures >= (if (e is UpdateDamaged) 3 else TRIES)) throw e
					val end = System.currentTimeMillis() + (pause shl (failures - 1))
					while (System.currentTimeMillis() < end) {
						stopIfCancelled()
						Thread.sleep(minOf(200, pause))
					}
				}
			}
			finished += request.to - request.from
		}
	}

	private fun read(stream: InputStream, into: ByteArray, progress: (Long) -> Unit) {
		var filled = 0
		while (filled < into.size) {
			stopIfCancelled()
			val count = stream.read(into, filled, minOf(BUFFER, into.size - filled))
			if (count < 0) throw EOFException("The connection ended early")
			filled += count
			progress(filled.toLong())
		}
	}

	private fun inflate(stored: ByteArray, length: Int): ByteArray? {
		val inflater = Inflater(true)
		try {
			val bytes = ByteArray(length)
			inflater.setInput(stored)
			var filled = 0
			while (filled < length) {
				val count = inflater.inflate(bytes, filled, length - filled)
				if (count == 0) return null
				filled += count
			}
			return bytes
		} catch (e: java.util.zip.DataFormatException) {
			return null
		} finally {
			inflater.end()
		}
	}

	/** Writes the finished APK. Throws when any part of it, or the whole, is not what was published. */
	fun write(out: OutputStream, progress: (Long, Long) -> Unit = { _, _ -> }) {
		val whole = MessageDigest.getInstance("SHA-256")
		var written = 0L
		for (segment in manifest.segments) {
			stopIfCancelled()
			val chunk = chunks[segment.chunk]
			val from = place[segment.chunk]
			val bytes = when (from) {
				MISSING -> null
				PART -> loadPart(segment.chunk)
				else -> ByteArray(chunk.length).also { apk.read(from, it, it.size) }.takeIf { sha(it) == chunk.sha }
			} ?: throw UpdateDamaged("A part of the update is missing or damaged")
			whole.update(bytes)
			out.write(bytes)
			written += bytes.size
			progress(written, manifest.size)
		}
		if (written != manifest.size || hex(whole.digest()) != manifest.sha) throw UpdateDamaged("The finished update is damaged")
	}

	private fun savePart(index: Int, bytes: ByteArray) {
		folder.mkdirs()
		val temporary = File(folder, "part.tmp")
		FileOutputStream(temporary).use { it.write(bytes) }
		val file = File(folder, chunks[index].sha)
		if (!temporary.renameTo(file)) throw IOException("Cannot save a part of the update")
		place[index] = PART
	}

	private fun loadPart(index: Int): ByteArray? {
		val file = File(folder, chunks[index].sha)
		if (file.length() != chunks[index].length.toLong()) return null
		val bytes = file.readBytes()
		if (sha(bytes) == chunks[index].sha) return bytes
		file.delete()
		return null
	}

	/** Deletes pieces of another version. */
	fun deleteOldParts() {
		val names = chunks.mapTo(HashSet()) { it.sha }
		folder.listFiles()?.forEach { if (it.name !in names) it.delete() }
	}

	private fun stopIfCancelled() {
		if (cancelled()) throw UpdateCancelled()
	}

	override fun close() = apk.close()

	companion object {
		private const val MISSING = -1L
		private const val PART = -2L
		private const val BUFFER = 64 shl 10
		private const val GAP = 32 shl 10
		private const val REQUEST = 8 shl 20
		private const val TRIES = 5

		private val digits = "0123456789abcdef".toCharArray()

		fun sha(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

		private fun hex(bytes: ByteArray) = buildString(bytes.size * 2) {
			for (byte in bytes) append(digits[byte.toInt() shr 4 and 15]).append(digits[byte.toInt() and 15])
		}
	}
}
