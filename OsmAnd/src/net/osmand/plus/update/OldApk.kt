package net.osmand.plus.update

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads the parts of an installed APK where they lie, without unpacking them. */
class OldApk(file: File) : Closeable {

	class Entry(val name: String, val method: Int, val crc: Long, val stored: Long, val size: Long, val header: Long)

	private val input = RandomAccessFile(file, "r")

	/** Where the zip's table of contents starts. */
	val directory: Long
	val entries: List<Entry>

	init {
		try {
			val tail = read(maxOf(0, input.length() - 65557), minOf(65557, input.length()).toInt())
			var end = tail.capacity() - 22
			while (end >= 0 && !(tail.getInt(end) == 0x06054b50 && end + 22 + short(tail, end + 20) == tail.capacity())) end--
			if (end < 0) throw IOException("Not a complete APK")
			val count = short(tail, end + 10)
			directory = int(tail, end + 16)
			val table = read(directory, int(tail, end + 12).toInt())
			var at = 0
			entries = List(count) {
				if (table.getInt(at) != 0x02014b50) throw IOException("Damaged APK")
				val length = short(table, at + 28)
				val name = String(table.array(), at + 46, length)
				val entry = Entry(name, short(table, at + 10), int(table, at + 16), int(table, at + 20), int(table, at + 24), int(table, at + 42))
				at += 46 + length + short(table, at + 30) + short(table, at + 32)
				entry
			}
		} catch (e: Exception) {
			input.close()
			throw e as? IOException ?: IOException("Damaged APK", e)
		}
	}

	private fun short(buffer: ByteBuffer, at: Int) = buffer.getShort(at).toInt() and 0xffff
	private fun int(buffer: ByteBuffer, at: Int) = buffer.getInt(at).toLong() and 0xffffffffL

	private fun read(from: Long, length: Int): ByteBuffer {
		val bytes = ByteArray(length)
		read(from, bytes, length)
		return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
	}

	fun read(from: Long, into: ByteArray, length: Int) {
		input.seek(from)
		input.readFully(into, 0, length)
	}

	/** Where the content of a file starts, after its own header. */
	fun content(entry: Entry): Long {
		val header = read(entry.header, 30)
		if (header.getInt(0) != 0x04034b50) throw IOException("Damaged APK")
		return entry.header + 30 + short(header, 26) + short(header, 28)
	}

	/** The compressed bytes of a file. Only one may be read at a time. */
	fun stream(entry: Entry): InputStream {
		var left = entry.stored
		input.seek(content(entry))
		return object : InputStream() {
			override fun read(): Int {
				val one = ByteArray(1)
				return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
			}

			override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
				if (left <= 0) return -1
				val count = input.read(bytes, offset, minOf(left, length.toLong()).toInt())
				if (count > 0) left -= count
				return count
			}
		}
	}

	override fun close() = input.close()
}
