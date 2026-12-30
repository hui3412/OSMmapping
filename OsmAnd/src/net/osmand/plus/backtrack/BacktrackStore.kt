package net.osmand.plus.backtrack

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteStatement
import net.osmand.PlatformUtil
import net.osmand.util.MapUtils
import java.io.File

/**
 * Where dots, stays and parking spots are kept. They stay on the phone: this file is left out of Android's backup
 * (backtrack_backup.xml, backtrack_backup_old.xml) and OsmAnd Cloud does not know about it.
 *
 * To draw years of dots quickly, "cells" keeps only the newest dot of each map tile at a few zoom levels.
 */
class BacktrackStore(private val context: Context, onDamaged: () -> Unit) : SQLiteOpenHelper(context, "backtrack.db", null, 4,
	// Android's own handler deletes a damaged file
	DatabaseErrorHandler { db ->
		putAside(context, db)
		onDamaged()
	}) {

	init {
		// Lets the map read while a position is written
		setWriteAheadLoggingEnabled(true)
	}

	override fun onCreate(db: SQLiteDatabase) {
		db.execSQL("CREATE TABLE dots (time INTEGER PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL)")
		createVersion2(db)
		createVersion3(db)
		createVersion4(db)
	}

	override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
		if (oldVersion < 2) {
			createVersion2(db)
			val insert = db.compileStatement(ADD_CELL)
			db.rawQuery("SELECT time, lat, lon FROM dots ORDER BY time", null).use {
				while (it.moveToNext()) addCells(insert, dot(it))
			}
		}
		if (oldVersion < 3) createVersion3(db)
		if (oldVersion < 4) createVersion4(db)
	}

	private fun createVersion2(db: SQLiteDatabase) {
		db.execSQL("CREATE INDEX dots_place ON dots (lat, lon)")
		db.execSQL("CREATE TABLE cells (level INTEGER NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, time INTEGER NOT NULL, " +
			"lat REAL NOT NULL, lon REAL NOT NULL, PRIMARY KEY (level, x, y)) WITHOUT ROWID")
		db.execSQL("CREATE TABLE stays (arrival INTEGER PRIMARY KEY, departure INTEGER NOT NULL, lat REAL NOT NULL, " +
			"lon REAL NOT NULL, open INTEGER NOT NULL, name TEXT)")
		db.execSQL("CREATE TABLE cars (time INTEGER PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL, " +
			"manual INTEGER NOT NULL, gone INTEGER NOT NULL)")
		db.execSQL("CREATE TABLE state (name TEXT PRIMARY KEY, value TEXT NOT NULL)")
	}

	/** Only adds: nothing that is there already changes. */
	private fun createVersion3(db: SQLiteDatabase) {
		db.execSQL("ALTER TABLE cars ADD COLUMN meter INTEGER NOT NULL DEFAULT 0")
		db.execSQL("CREATE TABLE bikes (time INTEGER PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL, " +
			"manual INTEGER NOT NULL, gone INTEGER NOT NULL, meter INTEGER NOT NULL DEFAULT 0)")
	}

	/** Dots held back while the user stayed somewhere. Only "Show every dot" shows them. */
	private fun createVersion4(db: SQLiteDatabase) {
		db.execSQL("CREATE TABLE drift (time INTEGER PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL)")
	}

	// Dots

	private fun dot(row: Cursor) = BacktrackDot(row.getLong(0), row.getDouble(1), row.getDouble(2))

	private fun dots(sql: String, vararg args: Any): List<BacktrackDot> =
		readableDatabase.rawQuery(sql, args.map { it.toString() }.toTypedArray()).use {
			val dots = ArrayList<BacktrackDot>()
			while (it.moveToNext()) dots.add(dot(it))
			dots
		}

	private fun addCells(insert: SQLiteStatement, dot: BacktrackDot) {
		val x = MapUtils.get31TileNumberX(dot.lon)
		val y = MapUtils.get31TileNumberY(dot.lat)
		for (level in LEVELS) {
			insert.bindLong(1, level.toLong())
			insert.bindLong(2, (x shr (31 - level)).toLong())
			insert.bindLong(3, (y shr (31 - level)).toLong())
			insert.bindLong(4, dot.time)
			insert.bindDouble(5, dot.lat)
			insert.bindDouble(6, dot.lon)
			insert.execute()
		}
	}

	fun add(dot: BacktrackDot) = change { db ->
		db.insertWithOnConflict("dots", null, ContentValues().apply {
			put("time", dot.time)
			put("lat", dot.lat)
			put("lon", dot.lon)
		}, SQLiteDatabase.CONFLICT_REPLACE)
		db.compileStatement(ADD_CELL).use { addCells(it, dot) }
		// It was held back until now
		db.execSQL("DELETE FROM drift WHERE time = ${dot.time}")
	}

	fun addDrift(dot: BacktrackDot) = change { db ->
		db.insertWithOnConflict("drift", null, ContentValues().apply {
			put("time", dot.time)
			put("lat", dot.lat)
			put("lon", dot.lon)
		}, SQLiteDatabase.CONFLICT_REPLACE)
	}

	fun drift(from: Long, to: Long): List<BacktrackDot> =
		dots("SELECT time, lat, lon FROM drift WHERE time >= ? AND time < ? ORDER BY time", from, to)

	/** Newest first. */
	fun driftIn(left: Double, top: Double, right: Double, bottom: Double, since: Long): List<BacktrackDot> =
		dots("SELECT time, lat, lon FROM drift WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ? AND time >= ? " +
			"ORDER BY time DESC LIMIT $MAX_ROWS", bottom, top, left, right, since)

	/** Moves dots to the table "drift". All of it is done, or nothing. */
	fun putAside(dots: List<BacktrackDot>, state: Map<String, String>) = change { db ->
		if (dots.isNotEmpty()) {
			db.compileStatement("INSERT OR REPLACE INTO drift SELECT time, lat, lon FROM dots WHERE time = ?").use { copy ->
				db.compileStatement("DELETE FROM dots WHERE time = ?").use { delete ->
					for (dot in dots) {
						copy.bindLong(1, dot.time)
						copy.execute()
						delete.bindLong(1, dot.time)
						delete.execute()
					}
				}
			}
			// A cell may have shown one of them instead of another dot
			db.delete("cells", null, null)
			db.compileStatement(ADD_CELL).use { insert ->
				db.rawQuery("SELECT time, lat, lon FROM dots ORDER BY time", null).use { while (it.moveToNext()) addCells(insert, dot(it)) }
			}
		}
		put(db, state)
	}

	fun lastDot(): BacktrackDot? = dots("SELECT time, lat, lon FROM dots ORDER BY time DESC LIMIT 1").firstOrNull()

	/** Oldest first, up to but not including [to]. */
	fun dots(from: Long, to: Long): List<BacktrackDot> =
		dots("SELECT time, lat, lon FROM dots WHERE time >= ? AND time < ? ORDER BY time", from, to)

	fun dotsAfter(time: Long, limit: Int): List<BacktrackDot> =
		dots("SELECT time, lat, lon FROM dots WHERE time > ? ORDER BY time LIMIT ?", time, limit)

	fun dotCount(): Long = readableDatabase.rawQuery("SELECT COUNT(*) FROM dots", null).use {
		if (it.moveToFirst()) it.getLong(0) else 0
	}

	/** Dots in an area, newest first. When zoomed out, only the newest of those that are close together. */
	fun dotsIn(left: Double, top: Double, right: Double, bottom: Double, zoom: Int, since: Long): List<BacktrackDot> {
		val level = LEVELS.firstOrNull { it >= zoom + DETAIL }
			?: return dots("SELECT time, lat, lon FROM dots INDEXED BY dots_place WHERE lat BETWEEN ? AND ? AND " +
				"lon BETWEEN ? AND ? AND time >= ? ORDER BY time DESC LIMIT $MAX_ROWS", bottom, top, left, right, since)
		val shift = 31 - level
		return dots("SELECT time, lat, lon FROM cells WHERE level = ? AND x BETWEEN ? AND ? AND y BETWEEN ? AND ? AND time >= ? " +
			"ORDER BY time DESC LIMIT $MAX_ROWS", level,
			MapUtils.get31TileNumberX(left) shr shift, MapUtils.get31TileNumberX(right) shr shift,
			MapUtils.get31TileNumberY(top) shr shift, MapUtils.get31TileNumberY(bottom) shr shift, since)
	}

	// Stays

	private fun stays(sql: String, vararg args: Any): List<Stay> =
		readableDatabase.rawQuery("SELECT arrival, departure, lat, lon, open, name FROM stays $sql",
			args.map { it.toString() }.toTypedArray()).use {
			val stays = ArrayList<Stay>()
			while (it.moveToNext()) stays.add(Stay(it.getLong(0), it.getLong(1), it.getDouble(2), it.getDouble(3),
				it.getInt(4) != 0, it.getString(5)))
			stays
		}

	/** Oldest first. */
	fun stays(): List<Stay> = stays("ORDER BY arrival")

	fun stays(from: Long, to: Long): List<Stay> = stays("WHERE arrival < ? AND departure >= ? ORDER BY arrival", to, from)

	fun staysIn(left: Double, top: Double, right: Double, bottom: Double): List<Stay> =
		stays("WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ? ORDER BY arrival", bottom, top, left, right)

	fun namelessStays(): List<Stay> = stays("WHERE name IS NULL ORDER BY arrival")

	/** Adds a stay, or replaces the one with the same arrival but keeps its name. */
	fun save(stay: Stay) = change { db ->
		val values = ContentValues().apply {
			put("departure", stay.departure)
			put("lat", stay.lat)
			put("lon", stay.lon)
			put("open", if (stay.open) 1 else 0)
		}
		if (db.update("stays", values, "arrival = ?", arrayOf("${stay.arrival}")) == 0) {
			values.put("arrival", stay.arrival)
			db.insert("stays", null, values)
		}
		// Only one can be going on
		if (stay.open) db.execSQL("UPDATE stays SET open = 0 WHERE open = 1 AND arrival <> ${stay.arrival}")
	}

	fun name(stays: List<Stay>, name: String) = change { db ->
		val values = ContentValues().apply { put("name", name) }
		for (stay in stays) db.update("stays", values, "arrival = ? AND name IS NULL", arrayOf("${stay.arrival}"))
	}

	// Parked car and bike. Each has its own table, so that one never takes the place of the other.

	private fun table(bike: Boolean) = if (bike) "bikes" else "cars"

	private fun parked(bike: Boolean, where: String): List<ParkedCar> =
		readableDatabase.rawQuery("SELECT time, lat, lon, manual, meter FROM ${table(bike)} $where", null).use {
			val spots = ArrayList<ParkedCar>()
			while (it.moveToNext()) spots.add(ParkedCar(it.getLong(0), it.getDouble(1), it.getDouble(2), it.getInt(3) != 0,
				it.getLong(4), bike))
			spots
		}

	/** All spots of the car and the bike, oldest first. */
	fun allParked(): List<ParkedCar> = (parked(false, "") + parked(true, "")).sortedBy { it.time }

	/** The one that is still there. */
	fun parked(bike: Boolean): ParkedCar? = parked(bike, "WHERE gone = 0 ORDER BY time DESC LIMIT 1").firstOrNull()

	/** The newest one, also when it is gone. */
	fun lastParked(bike: Boolean): ParkedCar? = parked(bike, "ORDER BY time DESC LIMIT 1").firstOrNull()

	fun park(spot: ParkedCar) = change { db ->
		db.execSQL("UPDATE ${table(spot.bike)} SET gone = 1 WHERE gone = 0")
		db.insertWithOnConflict(table(spot.bike), null, ContentValues().apply {
			put("time", spot.time)
			put("lat", spot.lat)
			put("lon", spot.lon)
			put("manual", if (spot.manual) 1 else 0)
			put("gone", 0)
			put("meter", spot.meter)
		}, SQLiteDatabase.CONFLICT_REPLACE)
	}

	fun unpark(bike: Boolean) = change { it.execSQL("UPDATE ${table(bike)} SET gone = 1 WHERE gone = 0") }

	fun setMeter(spot: ParkedCar) = change { it.execSQL("UPDATE ${table(spot.bike)} SET meter = ${spot.meter} WHERE time = ${spot.time}") }

	// What the detectors know so far, so that they go on after Android ended the app

	fun state(name: String): String? = readableDatabase.rawQuery("SELECT value FROM state WHERE name = ?", arrayOf(name)).use {
		if (it.moveToFirst()) it.getString(0) else null
	}

	fun saveState(values: Map<String, String>) = change { put(it, values) }

	private fun put(db: SQLiteDatabase, values: Map<String, String>) {
		for ((name, value) in values) {
			db.execSQL("INSERT OR REPLACE INTO state (name, value) VALUES (?, ?)", arrayOf(name, value))
		}
	}

	/**
	 * Adds what is missing from a history file: all of it, or nothing when [read] throws. The file has whole seconds, so an
	 * entry within the same second is the same one. Returns how many entries were new.
	 */
	fun restore(read: (BacktrackReader.Target) -> Unit): Int {
		var added = 0
		change { db ->
			fun missing(table: String, time: String) = "WHERE NOT EXISTS (SELECT 1 FROM $table WHERE $time BETWEEN ?1 AND ?1 + 999)"
			val dots = db.compileStatement("INSERT INTO dots (time, lat, lon) SELECT ?1, ?2, ?3 " + missing("dots", "time"))
			val cells = db.compileStatement(ADD_OLD_CELL)
			val stays = db.compileStatement("INSERT INTO stays (arrival, departure, lat, lon, open, name) " +
				"SELECT ?1, ?2, ?3, ?4, 0, ?5 " + missing("stays", "arrival"))
			// Where the car is now is not known from an old file
			fun parked(table: String) = db.compileStatement("INSERT INTO $table (time, lat, lon, manual, gone, meter) " +
				"SELECT ?1, ?2, ?3, ?4, 1, ?5 " + missing(table, "time"))
			val cars = parked("cars")
			val bikes = parked("bikes")
			read(object : BacktrackReader.Target {
				override fun add(dot: BacktrackDot) {
					dots.bindLong(1, dot.time)
					dots.bindDouble(2, dot.lat)
					dots.bindDouble(3, dot.lon)
					if (dots.executeUpdateDelete() == 0) return
					addCells(cells, dot)
					added++
				}

				override fun add(stay: Stay) {
					stays.bindLong(1, stay.arrival)
					stays.bindLong(2, stay.departure)
					stays.bindDouble(3, stay.lat)
					stays.bindDouble(4, stay.lon)
					if (stay.name == null) stays.bindNull(5) else stays.bindString(5, stay.name)
					added += stays.executeUpdateDelete()
				}

				override fun add(car: ParkedCar) {
					val insert = if (car.bike) bikes else cars
					insert.bindLong(1, car.time)
					insert.bindDouble(2, car.lat)
					insert.bindDouble(3, car.lon)
					insert.bindLong(4, if (car.manual) 1 else 0)
					insert.bindLong(5, car.meter)
					added += insert.executeUpdateDelete()
				}
			})
		}
		return added
	}

	// Deleting

	fun deleteBefore(time: Long) = change { db ->
		val limit = arrayOf("$time")
		db.delete("dots", "time < ?", limit)
		db.delete("cells", "time < ?", limit)
		db.delete("drift", "time < ?", limit)
		db.delete("stays", "departure < ?", limit)
		// The car or bike may have been parked for a long time
		for (table in listOf("cars", "bikes")) db.delete(table, "time < ? AND gone = 1", limit)
	}

	fun clear() {
		change { db -> for (table in listOf("dots", "drift", "cells", "stays", "cars", "bikes", "state")) db.delete(table, null, null) }
		damagedFolder(context).listFiles()?.forEach { it.delete() }
		// Gives the space back, so that nothing stays behind in the file
		try {
			writableDatabase.execSQL("VACUUM")
			writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
		} catch (e: SQLException) {
			// Needs free space, and no export that is reading. The history itself is gone already.
			log.error("Backtrack: could not shrink the file", e)
		}
	}

	private inline fun change(action: (SQLiteDatabase) -> Unit) {
		val db = writableDatabase
		db.beginTransaction()
		try {
			action(db)
			db.setTransactionSuccessful()
		} finally {
			db.endTransaction()
		}
	}

	companion object {
		private val log = PlatformUtil.getLog(BacktrackStore::class.java)

		/** Android never backs this folder up by itself. */
		private fun damagedFolder(context: Context) = File(context.noBackupFilesDir, "backtrack_damaged")

		/** Moves a damaged file out of the way, so that a new one is started and nothing is lost. */
		private fun putAside(context: Context, db: SQLiteDatabase) {
			val path = db.path
			log.error("Backtrack: the history file is damaged")
			try {
				// Not yet open when the damage shows while opening; Android then opens it again
				if (db.isOpen) db.close()
			} catch (e: RuntimeException) {
				log.error("Backtrack: cannot close the damaged file", e)
			}
			val folder = damagedFolder(context)
			folder.mkdirs()
			val name = "backtrack-${System.currentTimeMillis()}.db"
			for (end in listOf("", "-wal", "-shm", "-journal")) File(path + end).renameTo(File(folder, name + end))
		}
		/** Tiles this many levels below the zoom are 8 dp wide on the screen. */
		const val DETAIL = 5
		private val LEVELS = intArrayOf(8, 11, 14, 17, 20)
		private const val MAX_ROWS = 20_000
		private const val ADD_CELL = "INSERT OR REPLACE INTO cells (level, x, y, time, lat, lon) VALUES (?, ?, ?, ?, ?, ?)"
		/** The same for a dot that may be older than the one already there. */
		private const val ADD_OLD_CELL = "INSERT OR REPLACE INTO cells (level, x, y, time, lat, lon) SELECT ?1, ?2, ?3, ?4, ?5, ?6 " +
			"WHERE NOT EXISTS (SELECT 1 FROM cells WHERE level = ?1 AND x = ?2 AND y = ?3 AND time > ?4)"
	}
}
