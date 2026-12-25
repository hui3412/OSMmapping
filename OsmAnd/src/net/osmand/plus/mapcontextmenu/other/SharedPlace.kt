package net.osmand.plus.mapcontextmenu.other

import net.osmand.util.GeoPointParserUtil
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/** What a link or a text from another app says about a place. Has no Android in it, so it can be tested on a computer. */
sealed class SharedPlace {

	class Point(val lat: Double, val lon: Double, val zoom: Int, val name: String?) : SharedPlace()

	/** An address or a name to search for. */
	class Search(val text: String) : SharedPlace()

	/** Only the internet knows where it leads. [canFollow] is false for sites this app does not contact. */
	class ShortLink(val url: String, val name: String?, val canFollow: Boolean) : SharedPlace()

	companion object {
		private val LINK = Regex("""(?:https?://|geo:|osmand\.geo:)\S+""", RegexOption.IGNORE_CASE)
		private val SHORT = Regex("""https?://(?:maps\.app\.goo\.gl|app\.goo\.gl|goo\.gl)/\S+""", RegexOption.IGNORE_CASE)
		private val SHORT_OTHER = Regex("""https?://(?:maps\.apple|share\.google|g\.co)/\S+""", RegexOption.IGNORE_CASE)
		private val GEO = Regex("""(?:osmand\.)?geo:(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
		private val GOOGLE_NAME = Regex("""/maps/place/([^/@?]+)/""")
		private const val MAX_NAME = 80

		/** A shared text: often a name, an address and a link, each on its own line. */
		fun read(text: String): SharedPlace {
			val name = nameIn(text)
			var short: ShortLink? = null
			var search: Search? = null
			for (match in LINK.findAll(text)) {
				when (val place = readLink(withoutPunctuation(match.value)) ?: continue) {
					is Point -> return Point(place.lat, place.lon, place.zoom, place.name ?: name)
					is ShortLink -> if (short == null) short = ShortLink(place.url, name, place.canFollow)
					is Search -> if (search == null) search = place
				}
			}
			return short ?: search ?: Search(text.trim())
		}

		/** Null when the link says nothing about a place. */
		fun readLink(link: String): SharedPlace? {
			if (SHORT.matches(link)) return ShortLink(link, null, true)
			if (SHORT_OTHER.matches(link)) return ShortLink(link, null, false)
			// Of directions, the last one is the destination
			val points = try { GeoPointParserUtil.parsePoints(link) } catch (e: RuntimeException) { null }
			val place = points?.lastOrNull { it != null } ?: return null
			if (place.isGeoPoint) {
				val valid = place.latitude in -90.0..90.0 && place.longitude in -180.0..180.0
				if (!valid || place.latitude == 0.0 && place.longitude == 0.0) return null
				return Point(place.latitude, place.longitude, place.zoom, clean(place.label) ?: googleName(link))
			}
			val query = place.query?.trim()
			if (query.isNullOrEmpty()) return null
			// "geo:45.5,-73.5?q=12 rue Rachel, Montréal": the exact position is better than searching for the address
			val at = GEO.find(link)?.destructured
			if (at != null && query.any { it.isDigit() || it == ',' }) {
				val (lat, lon) = at
				if (lat.toDouble() != 0.0 || lon.toDouble() != 0.0) return Point(lat.toDouble(), lon.toDouble(), place.zoom, clean(query))
			}
			return Search(query)
		}

		/** The end of a sentence is not part of the link. A bracket is, when it was opened in it: "geo:0,0?q=45.5,-73.5(Name)". */
		private fun withoutPunctuation(link: String): String {
			var end = link.length
			while (end > 0) {
				val last = link[end - 1]
				val part = link.substring(0, end)
				if (last in ".,;:!?>\"'" || last == ')' && part.count { it == ')' } > part.count { it == '(' }) end-- else break
			}
			return link.substring(0, end)
		}

		private fun googleName(link: String) = GOOGLE_NAME.find(link)?.let {
			clean(try { URLDecoder.decode(it.groupValues[1], "UTF-8") } catch (e: IllegalArgumentException) { null })
		}

		private fun nameIn(text: String): String? {
			for (line in text.lines()) {
				val rest = line.replace(LINK, "").trim()
				// "Google Maps: https://..." has no name in it
				if (rest.endsWith(":")) continue
				return clean(rest) ?: continue
			}
			return null
		}

		/** Null for coordinates and for what is too long to be a name. */
		private fun clean(name: String?): String? {
			val trimmed = name?.trim()?.trim('-', '·', ' ') ?: return null
			return trimmed.takeIf { it.length <= MAX_NAME && it.any { c -> c.isLetter() && c !in "NSEWO" } }
		}
	}
}

/** Links to a place that open in the map app of whoever gets them, or in a browser. */
object MapLinks {

	private fun at(lat: Double, lon: Double) = String.format(Locale.US, "%.5f,%.5f", lat, lon)

	/** Apple Maps shows a pin only when there is a label. */
	@JvmStatic
	fun apple(lat: Double, lon: Double, name: String?): String =
		"https://maps.apple.com/?ll=" + at(lat, lon) + "&q=" + if (name.isNullOrBlank()) at(lat, lon) else URLEncoder.encode(name.trim(), "UTF-8")

	@JvmStatic
	fun google(lat: Double, lon: Double): String = "https://www.google.com/maps/search/?api=1&query=" + at(lat, lon)
}
