package net.osmand.plus.backtrack

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** One dot of the general backtrack. */
data class BacktrackDot(val time: Long, val lat: Double, val lon: Double)

/** Where the dots are kept. They stay on the phone. */
class BacktrackStore(context: Context) : SQLiteOpenHelper(context, "backtrack.db", null, 1) {

	override fun onCreate(db: SQLiteDatabase) {
		db.execSQL("CREATE TABLE dots (time INTEGER PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL)")
	}

	override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

	fun add(dot: BacktrackDot) {
		writableDatabase.insertWithOnConflict("dots", null, ContentValues().apply {
			put("time", dot.time)
			put("lat", dot.lat)
			put("lon", dot.lon)
		}, SQLiteDatabase.CONFLICT_REPLACE)
	}

	/** Oldest first. */
	fun since(time: Long): List<BacktrackDot> =
		readableDatabase.rawQuery("SELECT time, lat, lon FROM dots WHERE time >= ? ORDER BY time", arrayOf("$time")).use {
			val dots = ArrayList<BacktrackDot>(it.count)
			while (it.moveToNext()) dots.add(BacktrackDot(it.getLong(0), it.getDouble(1), it.getDouble(2)))
			dots
		}

	fun deleteBefore(time: Long) {
		writableDatabase.delete("dots", "time < ?", arrayOf("$time"))
	}

	fun clear() {
		writableDatabase.delete("dots", null, null)
	}
}
