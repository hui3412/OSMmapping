import net.osmand.plus.update.*
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Updating inside the app, from a real installed APK and the published pieces on disk. Compile with UpdateManifest.kt,
 * OldApk.kt and UpdateBuilder.kt and org.json, then run UpdateTestKt OLD.apk SITE_FOLDER NEW.apk WORK_FOLDER. The site folder is
 * what make_update.py wrote for NEW.apk. It fails with an exception, and empties the work folder.
 */
private class Disk(private val site: File) : UpdateServer {
	var sent = 0L
	var requests = 0
	var change: (InputStream, Int) -> InputStream = { stream, _ -> stream }

	override fun open(path: String, from: Long, to: Long): InputStream {
		requests++
		val file = FileInputStream(File(site, path))
		file.channel.position(from)
		var left = to - from
		return change(object : FilterInputStream(file) {
			override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
				if (left == 0L) return -1
				val count = super.read(bytes, offset, minOf(left, length.toLong(), 20_000L).toInt())
				left -= count
				sent += count
				return count
			}
		}, requests)
	}
}

/** Compares with the expected file instead of writing another 600 MB. */
private class Same(expected: File) : OutputStream() {
	private val stream = expected.inputStream().buffered(1 shl 20)
	var size = 0L

	override fun write(byte: Int) = write(byteArrayOf(byte.toByte()))
	override fun write(bytes: ByteArray, offset: Int, length: Int) {
		check(stream.readNBytes(length).contentEquals(bytes.copyOfRange(offset, offset + length))) { "Different near byte $size" }
		size += length
	}

	fun finish() = check(stream.read() == -1) { "Too short" }
}

private inline fun <reified T : Throwable> fails(action: () -> Unit) {
	try {
		action()
	} catch (e: Throwable) {
		if (e is T) return
		throw e
	}
	error("Expected ${T::class.simpleName}")
}

fun mb(bytes: Long) = "%.1f MB".format(bytes / 1e6)

fun main(args: Array<String>) {
	val (old, site, new, work) = args.map { File(it) }
	val text = File(site, "manifest.json").readText()
	val manifest = UpdateManifest.parse(text)
	val parts = File(work, "parts")
	parts.deleteRecursively()
	try {
		check(manifest.size == new.length())
		val estimate = UpdateBuilder(manifest, old, parts).use { it.match(quick = true); it.downloadSize }

		// The app is closed in the middle of the download
		var stop = false
		val first = Disk(site)
		UpdateBuilder(manifest, old, parts) { stop }.use { builder ->
			builder.match()
			println("Size told beforehand ${mb(estimate)}, real size ${mb(builder.downloadSize)} of ${mb(manifest.size)}")
			check(estimate == builder.downloadSize)
			val half = builder.downloadSize / 2
			fails<UpdateCancelled> { builder.download(first, 0) { done, _ -> if (done > half) stop = true } }
		}

		// The next try carries on, over a connection that drops once and damages one part
		val second = Disk(site)
		second.change = { stream, request ->
			var read = 0
			object : FilterInputStream(stream) {
				override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
					val count = super.read(bytes, offset, length)
					read += count
					if (request == 1 && read > 30_000) throw IOException("Connection lost")
					if (request == 2 && count > 0) bytes[offset] = (bytes[offset] + 1).toByte()
					return count
				}
			}
		}
		UpdateBuilder(manifest, old, parts).use { builder ->
			builder.match()
			val left = builder.downloadSize
			check(left < estimate) { "Nothing was kept" }
			var last = 0L
			builder.download(second, 0) { done, total ->
				check(total == left && done <= total)
				last = done
			}
			check(last == left)
			check(builder.downloadSize == 0L)
			println("Downloaded ${mb(first.sent)} before and ${mb(second.sent)} after the interruption")
			val out = Same(new)
			builder.write(out)
			out.finish()
			println("The new APK is identical, ${mb(out.size)}, ${mb(manifest.size - parts.walk().filter { it.isFile }.sumOf { it.length() })} reused")

			// A piece that got damaged on the phone is noticed, and downloaded again
			val part = parts.listFiles()!!.maxBy { it.length() }
			part.writeBytes(part.readBytes().also { it[0] = (it[0] + 1).toByte() })
			fails<UpdateDamaged> { builder.write(OutputStream.nullOutputStream()) }
		}
		UpdateBuilder(manifest, old, parts).use { builder ->
			builder.match()
			builder.download(Disk(site), 0)
			val out = Same(new)
			builder.write(out)
			out.finish()
		}

		// A newer version was published meanwhile, a file on the server is damaged, no connection
		parts.deleteRecursively()
		UpdateBuilder(manifest, old, parts).use { builder ->
			builder.match()
			val server = Disk(site)
			fails<UpdateGone> { builder.download({ _, _, _ -> throw UpdateGone() }, 0) }
			fails<IOException> { builder.download({ _, _, _ -> throw IOException("Offline") }, 0) }
			server.change = { stream, _ -> object : FilterInputStream(stream) {
				override fun read(bytes: ByteArray, offset: Int, length: Int) =
					super.read(bytes, offset, length).also { if (it > 0) bytes[offset] = (bytes[offset] + 1).toByte() }
			} }
			fails<UpdateDamaged> { builder.download(server, 0) }
			check(server.requests == 3)
			fails<UpdateDamaged> { builder.write(OutputStream.nullOutputStream()) }
		}

		fails<IOException> { UpdateManifest.parse(text.replaceFirst("data/", "../")) }
		// Cut inside a hash: after a comma the org.json used here, unlike the one in Android, never stops reading
		fails<IOException> { UpdateManifest.parse(text.substring(0, text.indexOf(manifest.chunks[manifest.chunks.size / 2].sha) + 9)) }
		fails<IOException> { UpdateManifest.parse("<html>Not found</html>") }
		println("Fine")
	} finally {
		parts.deleteRecursively()
	}
}
