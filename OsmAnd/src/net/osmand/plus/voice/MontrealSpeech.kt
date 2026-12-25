package net.osmand.plus.voice

import java.text.Normalizer
import java.util.Locale

internal object MontrealSpeech {
	private val numberPattern = Regex("""(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?""")
	private val smallNumbers = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
		"ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
	private val tens = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
	private val scales = listOf(1_000_000L to "million", 1000L to "thousand", 100L to "hundred")
	private fun numbers(text: String): String = numberPattern.replace(text) { match ->
		val parts = match.value.replace(",", "").split('.')
		val whole = parts[0].toLongOrNull()
		if (whole == null || whole >= 1_000_000_000 || (parts[0].startsWith("0") && parts[0].length > 1)) {
			match.value.map { if (it == '.') "point" else if (it == ',') "" else smallNumbers[it.digitToInt()] }.joinToString(" ")
		} else {
			val decimal = parts.getOrNull(1)?.map { smallNumbers[it.digitToInt()] }?.joinToString(" ")
			if (decimal == null) speakNumber(whole) else "${speakNumber(whole)} point $decimal"
		}
	}

	private fun speakNumber(number: Long): String {
		if (number < 20) return smallNumbers[number.toInt()]
		if (number < 100) {
			val unit = number % 10
			val prefix = tens[(number / 10).toInt()]
			return if (unit == 0L) prefix else "$prefix ${speakNumber(unit)}"
		}
		val (scale, name) = scales.first { number >= it.first }
		val prefix = "${speakNumber(number / scale)} $name"
		val remainder = number % scale
		return if (remainder == 0L) prefix else "$prefix ${speakNumber(remainder)}"
	}

	private val marks = Regex("""\p{M}+""")
	private val ordinal = Regex("""\b(\d{1,3})(?:eme|ere|er|re|e|st|nd|rd|th)\b""")
	private val word = Regex("""[a-z]+""")
	private val names = setOf("jean", "guy", "saint", "dame", "est", "jacques", "laurent",
		"montreal", "quebec", "talon", "notre", "neiges", "champlain")
	private val replacements = mapOf("rue" to "road", "st" to "saint", "ste" to "sainte",
		"boul" to "boulevard", "blvd" to "boulevard", "av" to "avenue", "ave" to "avenue",
		"ch" to "chemin", "aut" to "autoroute", "rte" to "route", "km" to "kilometers")
	private val irregular = mapOf("one" to "first", "two" to "second", "three" to "third",
		"five" to "fifth", "eight" to "eighth", "nine" to "ninth", "twelve" to "twelfth")

	private fun ordinalName(number: Long): String {
		val cardinal = speakNumber(number)
		val last = cardinal.substringAfterLast(' ')
		val suffix = irregular[last] ?: if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th"
		return cardinal.dropLast(last.length) + suffix
	}

	// The lexicon says "a" as the letter and "the" as "thee". A letter after a number ("exit 4 a") stays a letter.
	private val article = Regex("""\ba(?= (?:u turn|roundabout|minute|(?:nautical )?mile|kilometer|few|waypoint|favorite|place)\b)""")
	private val weakThe = Regex("""\bthe(?= [b-df-hj-np-tv-z])""")
	private val semicolon = Regex("""\s*;""")
	private val spaceBeforeMark = Regex("""\s+(?=[,.!?])""")
	private val repeatedComma = Regex(""",(?:\s*,)+|,\s*(?=[.!?])""")

	/** Prompts are joined from pieces, which leaves marks alone. A semicolon would split a street name in two sentences. */
	private fun tidyMarks(text: String): String =
		repeatedComma.replace(spaceBeforeMark.replace(semicolon.replace(text, ","), "")) { if (it.value.count { c -> c == ',' } > 1) "," else "" }
			.trim().trimStart(',', '.').trimEnd(',').trim()

	private fun plain(text: String): String = marks.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "")
		.replace("œ", "oe").replace("æ", "ae").replace("ß", "ss").replace('ø', 'o').replace('ł', 'l').replace('đ', 'd')

	// The engine takes everything between spaces and .,!?;: as one word, so "(metro)" or "peel/sherbrooke" is unknown to it
	private val pauseMark = Regex("""\s*[/|()\[\]{}·•–—]+\s*""")
	private val otherMark = Regex("""[^a-z0-9\s.,;:!?'-]+""")
	private val street = Regex("""(?<=[a-z] )st\b\.?(?=\s*(?:$|,|(?:[nsew]|north|south|east|west)\b))""") // "Main St", not "St-Denis"
	private val initial = Regex("""\b([a-z])\.(?=[\s-]*[a-z])""")
	private val compass = mapOf("e" to "est", "o" to "ouest", "n" to "nord", "s" to "sud", "w" to "west")
	private val compassLetter = Regex("""(?<=[a-z]{2} )([eonsw])\b\.?(?=\s*(?:$|[,;]|toward\b))""") // "Rue Ontario E", not "exit 4 O"
	private val elision = Regex("""\b([dl])'(?=([a-z]))""")
	private const val ELIDED = "qq" // before "leglise", which is said as one word
	private val saidInEnglish = setOf("café", "côte", "château")
	private val possessive = Regex("""(?<=[a-z]{2})'s\b""")
	private val gluedDigit = Regex("""(?<=\d)(?=[a-z])|(?<=[a-z])(?=\d)""")
	private val written = Regex("""[\p{L}\p{M}]+""")
	private val capitals = Regex("""(?<![\p{L}\p{M}])\p{Lu}{2,5}(?![\p{L}\p{M}])""")
	private val french = Regex("""[éèêëàâçîïôûœ]|\b(?:rue|de|du|des|le|la|les|et|aux?|ste?|saint|sainte|chemin|boul|boulevard|place|pont|parc|gare|chez|montée|rang|mont|pointe|ruelle|quai|voie)\b|\b[dl]['’]""")

	/** Words that [sounds] does not know are written the way they sound. Without it they stay as they are. */
	fun normalize(raw: String, sounds: WordSounds? = null): String {
		val composed = Normalizer.normalize(raw, Normalizer.Form.NFC)
		val lower = composed.lowercase(Locale.ROOT)
		val frenchName = french.containsMatchIn(lower)
		var text = plain(lower).replace('’', '\'')
			.replace(Regex("""\s*[&+]\s*"""), " and ").replace(pauseMark, ", ").replace(otherMark, " ")
			.replace(Regex("""\b(?:no|n)\b\.?\s*(?=\d)"""), "number ")
			.replace(street, "street").replace(possessive, "s").replace(initial, "$1 ")
		if (frenchName) text = compassLetter.replace(text) { compass.getValue(it.groupValues[1]) }
		text = text.replace(Regex("""\bpie[\s-]+ix\b"""), "mtlpie mtlneuf")
			.replace(Regex("""\b(a|qc)[ -]+(?=\d)""")) { if (it.groupValues[1] == "a") "autoroute " else "route " }
			.replace(Regex("""\b(st|ste|boul|blvd|av|ave|ch|aut|rte|carr|mt|rd|pl)\.(?=\s|$)"""), "$1")
			.replace(elision) {
				val (letter, next) = it.destructured
				if (sounds != null && next in "aeiouhy") ELIDED + letter else if (letter == "d") "de " else "le "
			}
			.replace(Regex("""\b(\d+),(\d{1,2})\b"""), "$1.$2")
			.replace('\'', ' ')
		text = ordinal.replace(text) { ordinalName(it.groupValues[1].toLong()) }
		text = gluedDigit.replace(text, " ").replace('-', ' ')
		text = word.replace(numbers(text)) {
			val token = replacements[it.value] ?: it.value
			if (token in names) "mtl$token" else token
		}.replace(Regex("""\s+"""), " ")
		text = weakThe.replace(article.replace(tidyMarks(text), "mtla"), "mtlthe")
		if (sounds == null) return text
		val accents = written.findAll(lower).associate { plain(it.value) to it.value }
		val codes = capitals.findAll(composed).map { plain(it.value.lowercase(Locale.ROOT)) }.toSet()
		return word.replace(text) {
			val token = it.value
			if (token.startsWith(ELIDED) && token.length > 3) {
				val name = token.drop(3)
				return@replace WordSounds.encode(token[2] + FrenchSounds.of(accents[name] ?: name))
			}
			val spelled = accents[token] ?: token
			when {
				// "Rue Guy", "Saint-Denis": the lexicon has both the English and the French word
				frenchName && token.length > 2 && token != "the" && sounds.knows("mtl$token") -> "mtl$token"
				// "Cité", "Côté", "Curé": without the accent they are English words
				spelled != token && spelled !in saidInEnglish && sounds.isEnglish(token) -> WordSounds.encode(FrenchSounds.of(spelled))
				sounds.knows(token) -> token
				else -> sounds.respell(token, spelled, token in codes, frenchName)
			}
		}
	}
}
