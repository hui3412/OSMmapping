package net.osmand.plus.voice

import java.io.InputStream

/**
 * How to say a word that is in neither lexicon. The engine skips such a word without a sound, so [respell] writes it in
 * characters it does know: montreal-lexicon.txt gives each phoneme of [SOUNDS] a Chinese character, which the engine
 * joins without the space it puts between words. No Android here; checked by tools/local-map/tests/VoicePromptsTest.kt.
 */
internal class WordSounds(lexicons: List<InputStream>) {

	/** Only sorted hashes of the words, 0.7 MB. A mix-up needs two words with the same 32 bits. */
	private val known: IntArray
	private val english: IntArray

	init {
		val lists = lexicons.map { it.use(::hashes) }
		known = lists.fold(IntArray(0)) { all, words -> all + words }.apply { sort() }
		english = lists.first().apply { sort() }
	}

	private val cache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
		override fun removeEldestEntry(eldest: Map.Entry<String, String>) = size > 200
	}

	fun knows(word: String): Boolean = known.binarySearch(hash(word)) >= 0

	/** In the first lexicon, which only has English sounds. */
	fun isEnglish(word: String): Boolean = english.binarySearch(hash(word)) >= 0

	/** [word] has only a-z. [written] is the same word with its accents, [frenchName] when the text around it is French. */
	fun respell(word: String, written: String = word, capitals: Boolean = false, frenchName: Boolean = false): String =
		synchronized(cache) {
			cache.getOrPut("$written $capitals $frenchName") { find(word, written, capitals, frenchName) }
		}

	private fun find(word: String, written: String, capitals: Boolean, frenchName: Boolean): String {
		ABBREVIATIONS[word]?.let { return it }
		val vowels = word.count { it in "aeiouy" }
		if (word.length == 1 || (capitals && word.length <= 3) || (vowels == 0 && word.length <= 5)) {
			return word.toList().joinToString(" ")
		}
		inflected(word)?.let { return it }
		val french = written != word || LooksLike.french(word, frenchName)
		// Two English words glued together, like "HomeStore", if nothing says French
		val plain = !french || (written == word && !frenchName && !LooksLike.surelyFrench(word))
		ending(word, french, plain)?.let { return it }
		if (plain) compound(word)?.let { return it }
		val sounds = if (french) FrenchSounds.of(written) else EnglishSounds.of(word)
		return if (sounds.isEmpty()) word.toList().joinToString(" ") else encode(sounds)
	}

	/** The bundled lexicon has few plurals: "restaurants" is "restaurant" and an s. */
	private fun inflected(word: String): String? {
		if (word.length < 5) return null
		fun base(cut: Int, add: String = "") = (word.dropLast(cut) + add).takeIf { it.length > 2 && knows(it) }
		if (word.endsWith("ies")) base(3, "y")?.let { return it + encode("z") }
		if (word.endsWith("es")) base(2)?.takeIf { HISSING.containsMatchIn(it) }?.let { return it + encode("ᵻz") }
		if (word.endsWith("s") && !word.endsWith("ss")) base(1)?.let {
			return it + encode(if (HISSING.containsMatchIn(it)) "ᵻz" else if (VOICELESS.containsMatchIn(it)) "s" else "z")
		}
		if (word.endsWith("ed")) (base(1) ?: base(2))?.let {
			return it + encode(if (it.trimEnd('e').last() in "td") "ᵻd" else if (VOICELESS.containsMatchIn(it) || HISSING.containsMatchIn(it)) "t" else "d")
		}
		if (word.endsWith("ing")) (base(3) ?: base(3, "e"))?.let { return it + encode("ɪŋ") }
		return null
	}

	/** "Drummondville" is a known name and a common ending. */
	private fun ending(word: String, french: Boolean, plain: Boolean): String? {
		for ((end, sounds) in ENDINGS) {
			if (!word.endsWith(end) || (!plain && end != "ville")) continue
			val start = word.dropLast(end.length)
			if (start.length < 3) continue
			if (knows(start)) return start + encode(sounds)
			if (end != "ville") continue
			return if (start.endsWith("s") && start.length > 3 && knows(start.dropLast(1))) start.dropLast(1) + encode("z$sounds")
			else encode((if (french) FrenchSounds.of(start) else EnglishSounds.of(start)) + sounds)
		}
		return null
	}

	private fun compound(word: String): String? = (4..word.length - 4).sortedBy { kotlin.math.abs(word.length - 2 * it) }
		.firstOrNull { knows(word.substring(0, it)) && knows(word.substring(it)) }
		?.let { word.substring(0, it) + " " + word.substring(it) }

	companion object {
		/** Kokoro's phonemes used here, in the order of their characters in montreal-lexicon.txt. */
		const val SOUNDS = "ˈˌaeiouyɑæɔɛəɪʊʌɜøœAIOWYᵊᵻ\u0303bdfhjklmnpstvwzɡŋɹɾʁʃʒʤʧðθ"
		const val FIRST_SOUND = '\u4e00'

		fun encode(sounds: String): String = sounds.mapNotNull { c ->
			SOUNDS.indexOf(c).takeIf { it >= 0 }?.let { FIRST_SOUND + it }
		}.joinToString("")

		private val HISSING = Regex("(?:s|x|z|ch|sh|ce|ge|se|ze)$")
		private val VOICELESS = Regex("(?:p|t|k|f|c|gh|ph|th)e?$")
		private val ENDINGS = listOf("ville" to "vɪl", "borough" to "bəɹO", "field" to "fild", "shire" to "ʃəɹ", "stone" to "stOn",
			"bridge" to "bɹɪʤ", "brook" to "bɹʊk", "wood" to "wʊd", "ford" to "fəɹd", "land" to "lənd", "town" to "tWn",
			"side" to "sId", "dale" to "dAl", "grove" to "ɡɹOv", "burn" to "bəɹn", "burg" to "bəɹɡ", "bury" to "bɛɹi", "view" to "vju",
			"shore" to "ʃɔɹ", "worth" to "wəɹθ", "mount" to "mWnt", "mont" to "mɑnt", "mart" to "mɑɹt", "ton" to "tən",
			"ham" to "əm", "ley" to "li", "man" to "mən", "son" to "sən")
		private val ABBREVIATIONS = mapOf("mt" to "mount", "mtn" to "mountain", "hwy" to "highway", "pkwy" to "parkway",
			"rd" to "road", "ct" to "court", "pl" to "place", "bd" to "boulevard", "sq" to "square", "ltd" to "limited",
			"carr" to "carrefour", "hop" to "hopital", "bldg" to "building", "pte" to "pointe", "mgr" to "mtlmonseigneur", "stn" to "station", "xxiii" to "twenty three", "xiii" to "thirteen",
			"xiv" to "fourteen", "xvi" to "sixteen", "vii" to "seven", "viii" to "eight")

		private const val START = -0x7ee3623b
		private fun step(hash: Int, code: Int) = (hash xor code) * 16777619
		private fun hash(word: String) = word.fold(START) { hash, c -> step(hash, c.code) }

		/** The words of a lexicon: every line up to its first space. */
		private fun hashes(stream: InputStream): IntArray {
			var words = IntArray(1 shl 16)
			var count = 0
			val buffer = ByteArray(1 shl 16)
			var hash = START
			var inWord = true
			while (true) {
				val size = stream.read(buffer)
				if (size < 0) break
				for (i in 0 until size) {
					val c = buffer[i].toInt()
					if (c == '\n'.code) {
						inWord = true
						hash = START
					} else if (inWord && c == ' '.code) {
						if (count == words.size) words = words.copyOf(count * 2)
						words[count++] = hash
						inWord = false
					} else if (inWord) {
						hash = step(hash, c)
					}
				}
			}
			return words.copyOf(count)
		}
	}
}

/** Montréal's names are French unless they look otherwise. */
private object LooksLike {
	private val strongEnglish = Regex("[kw]|sh|ck|ee|oo|gh|^th|th$|^mc|^mac[^aehiou]|ing$|ing[dt]on$|[^aeo]y$|(?:ley|ford|land|field|dale|burn|bury|stone|ridge|ham)$|[^s]ter$")
	private val strongFrench = Regex("eau|eux$|oux$|au[lx]t?$|[ao]is$|oi[tr]|ieu|i[eè]re|ier$|[eè]lle$|ette$|enne$|gn|qu|aill|eill|ouill|euil|oeu|ouc|oug|ouss|ouv|eur$|ault$|ent$|[^t]ion$|ais|^lh|^des|court$")
	private val englishEnds = Regex("(?:tons?|sons?|man|er|ers|es|co|mart|ex|us|berg|burg|ings|ity|ics|age|port|ware|line)$")

	fun surelyFrench(word: String) = strongFrench.containsMatchIn(word)

	fun french(word: String, frenchName: Boolean): Boolean {
		if (surelyFrench(word)) return true
		if (strongEnglish.containsMatchIn(word)) return false
		return frenchName || !englishEnds.containsMatchIn(word)
	}
}

/** Letter-to-sound rules for French, in the phonemes that montreal-lexicon.txt uses. */
internal object FrenchSounds {
	private const val VOWELS = "aeiouyàâäéèêëîïôöùûüœ"
	private const val SOUNDED = "aeiouyɑɔɛəøœ"

	fun of(name: String): String {
		var w = name.replace("æ", "é").replace("œ", "oe")
		// Silent letters at the end
		if (w.length > 3 && w.endsWith("s") && !w.endsWith("ss") && (!w.endsWith("us") || w.endsWith("ous")) && !w.endsWith("os")) w = w.dropLast(1)
		if (w.length > 3 && w.endsWith("x") && w[w.length - 2] in "uie" && !w.endsWith("ix") && !w.endsWith("ex")) w = w.dropLast(1)
		if (w.length > 3 && w.endsWith("ent")) w = w.dropLast(3) + "ant"
		val sounds = StringBuilder()
		if (w.length > 3 && (w.endsWith("er") || w.endsWith("ez"))) {
			w = w.dropLast(2) + "é"
		} else {
			if (w.length > 3 && w.endsWith("ault")) w = w.dropLast(2)
			if (w.length > 2 && w.last() in "tdp" && w[w.length - 2] !in "csptd") {
				w = w.dropLast(1)
				if (w.endsWith("e")) w = w.dropLast(1) + "è"
			}
			if (w.length > 3 && (w.endsWith("ng") || w.endsWith("nc") || w.endsWith("mb") || w.endsWith("rg"))) w = w.dropLast(1)
		}
		val muteEnd = w.length > 2 && w.endsWith("e") && w.dropLast(1).any { it in VOWELS }
		var i = 0
		fun at(k: Int) = if (k in w.indices) w[k] else '#'
		fun vowel(k: Int) = at(k) in VOWELS
		fun spoken(k: Int) = vowel(k) && !(muteEnd && k == w.length - 1)
		fun next(s: String) = w.startsWith(s, i)
		fun say(s: String, letters: Int) { sounds.append(s); i += letters }
		/** A vowel and n or m with nothing after it to carry the consonant. */
		fun nasal(letters: Int): Boolean {
			val n = at(i + letters)
			val after = at(i + letters + 1)
			return when (n) {
				'n' -> after !in VOWELS && after != 'n' && after != 'h'
				'm' -> after == 'b' || after == 'p'
				else -> false
			}
		}
		while (i < w.length) {
			val c = w[i]
			when {
				muteEnd && i == w.length - 1 -> i++
				next("eau") -> say("o", 3)
				next("aulne") -> say("on", 4)
				next("aun") && nasal(2) -> say("on", 3)
				next("au") || next("aû") -> say("o", 2)
				next("ueil") -> say("œj", if (at(i + 4) == 'l') 5 else 4)
				next("oeu") -> say(if (i + 3 >= w.length) "ø" else "œ", 3)
				next("euil") -> say("œj", if (at(i + 4) == 'l') 5 else 4)
				next("eu") || next("eû") -> say(if (i + 2 >= w.length || at(i + 2) in "sztd") "ø" else "œ", 2)
				next("ouill") -> say("uj", 5)
				(next("aill") || next("eill")) && i > 0 || next("aill") -> say(if (c == 'a') "aj" else "ɛj", 4)
				(next("ail") || next("eil")) && i + 3 == w.length -> say(if (c == 'a') "aj" else "ɛj", 3)
				next("oin") && nasal(2) -> say("wɛ\u0303", 3)
				next("oy") && spoken(i + 2) -> say("waj", 2)
				next("oi") || next("oî") || next("oy") -> say("wa", 2)
				next("ou") || next("où") || next("oû") || next("oü") -> say(if (spoken(i + 2) && i > 0) "w" else "u", 2)
				(next("ain") || next("ein") || next("aim")) && (nasal(2) || i + 3 == w.length) -> say("ɛ\u0303", 3)
				next("ay") && spoken(i + 2) -> say("ɛj", 2)
				next("ai") || next("aî") || next("ei") || next("ay") || next("ey") -> say("ɛ", 2)
				(next("ien") || next("yen")) && nasal(2) && (i + 3 == w.length || at(i + 3) in "sv") -> say("jɛ\u0303", 3)
				next("éen") && i + 3 == w.length -> say("eɛ\u0303", 3)
				next("um") && i + 2 == w.length -> say("ɔm", 2)
				next("om") && i + 2 == w.length -> say("ɔ\u0303", 2)
				c in "iîy" && nasal(1) -> say("ɛ\u0303", 2)
				c in "aâ" && nasal(1) -> say("ɑ\u0303", 2)
				c == 'e' && nasal(1) && !(i + 2 == w.length && at(i - 1) !in "éiy") -> say("ɑ\u0303", 2)
				c in "oô" && nasal(1) -> say("ɔ\u0303", 2)
				c == 'u' && nasal(1) -> say("œ\u0303", 2)
				next("ill") && i > 0 && !vowel(i - 1) -> say(if (at(i - 1) == 'v' || next("illa") || at(i + 3) == '#') "il" else "ij", 3)
				c == 'é' -> say("e", 1)
				c in "èêë" -> say("ɛ", 1)
				c == 'e' -> say(openE(w, i), 1)
				c in "aàä" -> say("a", 1)
				c == 'â' -> say("ɑ", 1)
				c in "ôö" -> say("o", 1)
				c == 'o' -> say(if (i == w.length - 1 || at(i + 1) == 's' && vowel(i + 2)) "o" else "ɔ", 1)
				c in "iîy" -> say(if (!spoken(i + 1)) "i" else if (i > 1 && at(i - 1) in "lr" && !vowel(i - 2) && at(i - 2) != at(i - 1)) "ij" else "j", 1)
				c == 'ï' -> say("i", 1)
				c in "uùûü" -> say(if (at(i + 1) in "ié" && c == 'u' && i > 0) "w" else "y", 1)
				next("sch") -> say("ʃ", 3)
				next("tch") -> say("ʧ", 3)
				next("chr") -> say("k", 2)
				next("ch") || next("sh") -> say("ʃ", 2)
				next("ph") -> say("f", 2)
				next("ck") -> say("k", 2)
				next("cc") && at(i + 2) in "eiéèy" -> say("ks", 2)
				c != 's' && c !in VOWELS && at(i + 1) == c -> i++
				next("sc") && at(i + 2) in "eiéèêy" -> say("s", 2)
				next("qu") -> say("k", if (at(i + 2) == '#') 1 else 2)
				c == 'q' -> say("k", 1)
				next("gn") -> say("nj", 2)
				next("gu") && at(i + 2) in "eiéèêy" -> say("ɡ", 2)
				next("ge") && at(i + 2) in "aoâô" -> say("ʒ", 2)
				c == 'g' -> say(if (at(i + 1) in "eiéèêëîy") "ʒ" else "ɡ", 1)
				c == 'c' -> say(if (at(i + 1) in "eiéèêëîy") "s" else "k", 1)
				c == 'ç' -> say("s", 1)
				next("tion") && i > 0 && at(i - 1) != 's' -> say("sj", 2)
				next("ss") -> say("s", 2)
				c == 's' -> say(if (i > 0 && vowel(i - 1) && vowel(i + 1)) "z" else "s", 1)
				c == 'j' -> say("ʒ", 1)
				c == 'r' -> say("ʁ", 1)
				c == 'x' -> say(if (at(i - 1) == 'e' && i == 1 && vowel(i + 1)) "ɡz" else "ks", 1)
				c == 'h' -> i++
				c in "bdfklmnptvwz" -> say(c.toString(), 1)
				else -> i++
			}
		}
		val last = sounds.indexOfLast { it in SOUNDED && it != 'ə' }
		return if (last < 0) sounds.toString() else sounds.insert(last, 'ˈ').toString()
	}

	/** An e without an accent. */
	private fun openE(w: String, i: Int): String {
		val a = w.getOrNull(i + 1) ?: return "e"
		val b = w.getOrNull(i + 2)
		if (a in VOWELS) return "e"
		if (b == null) return "ɛ"
		if (a == 'x' || a == b) return "ɛ"
		if (b in VOWELS || b == 'h' || (b in "lr" && a !in "lrnms") || (a == 'g' && b == 'n')) return "ə"
		return "ɛ"
	}
}

/** Letter-to-sound rules for English, for the shops and suburbs the lexicon lacks. */
internal object EnglishSounds {
	private const val SOUNDED = "æɑɔɛəɪiʊuʌɜAIOWYᵊᵻ"

	/** What stands before, the letters, what follows, the sounds. The first match counts. */
	private val rules: List<Pair<Regex, String>> = """
		^kn n;^wr ɹ;^ps s;^x z;^mc mək;^mac(?=[^aeiouh]) mək;tch ʧ;(?<=[aeiou])ch(?=[aeiou]) ʧ;sch sk;chr kɹ;ch ʧ;sh ʃ;ph f;th θ;wh w;ck k
		(?<=[aeiou])gh(?=t|$) ;gh ɡ;dge(?=$|[^aou]) ʤ;ng(?=$|s$|[^aeiou]) ŋ;nk ŋk;qu kw;q k;tion(?=$|s$) ʃən;sion(?=$|s$) ʒən;ture(?=$|s$) ʧəɹ
		cc(?=[eiy]) ks;sc(?=[eiy]) s;c(?=[eiy]) s;c k;gg ɡ;g(?=[eiy](?!$|r)) ʤ;g(?=e$|es$|y$) ʤ;g ɡ;j ʤ;x ks
		igh I;eigh A;ough O;augh ɔ;ow(?=$|s$|e) O;ow W;ou(?=r$) ʊ;ouis ui;ou W;oo(?=k|d$) ʊ;oo u;uu u;ui(?=ck|t) uɪ;oa O;oy Y;oi Y
		(?<=[^aeiou])eur$ əɹ;eau O;iew ju;que(?=$|s$) k;ee i;ear(?=$|[^aeiou]) ɪɹ;ea(?=d|th|v) ɛ;ea i;eu ju;ew u;ey$ i;ey A;ei A;ie(?=$|s$) i;ie i;ai A;ay A;au ɔ;aw(?![aeiou]) ɔ;ue$ u;ui u
		(?<=[^aeiou])ar(?=e$|es$) ɛɹ;arr æɹ;ar(?=$|[^aeiou]) ɑɹ;ar(?=[aeiou]) æɹ;or(?=e$) ɔɹ;or(?=$|[^aeiou]) ɔɹ;er$ əɹ;ers$ əɹz;er(?=[^aeiour]) əɹ;ir(?=$|[^aeiour]) əɹ;ur(?=$|[^aeiour]) əɹ;ire$ Iəɹ
		(?<=[a-z][^aeiou])ate$ At;(?<=[aeiouy][^aeiou])age$ ɪʤ;(?<=[aeiouy].{0,3})ey$ i;le$ ᵊl;(?<=[aeiouy][^aeiouy]{1,3})an$ ən;(?<=[aeiouy][^aeiouy]{1,3})o[nm]$ ən;(?<=[aeiouy][^aeiouy]{1,3})en$ ən;(?<=[aeiouy][^aeiouy]{1,3})el$ ᵊl;(?<=[aeiouy][^aeiouy]{1,3})al$ ᵊl;(?<=[aeiouy][^aeiouy]{1,3})ous$ əs;(?<=[aeiouy][^aeiouy]{1,3})us$ əs
		alk ɔk;al(?=l$|l[^aeiouy]|t|d) ɔl;a(?=[bcdfgklmnpstvz]es?$) A;a(?=[bcdfgklmnpstvz]ing) A;^a(?=[bcdfglmnprstv][aeiou]) ə;a$ ə;a(?=h) ɑ;wa(?=[nst]) wɑ;a(?=[bdkmnv][aiou]) ɑ;a æ
		(?<=[aeiouy][a-z]{0,6})e$ ;(?<=[aeiouy][a-z]{0,6}[^aeiouszx])es$ z;e(?=[bcdfgklmnpstvz]e$) i;^e(?=[bcdfglmnprstv][aeiou]) ᵻ;e$ i;e(?=[bcdfgklmnpstvz][aiou]) ə;e ɛ
		i(?=[bcdfgklmnpstvz]es?$) I;i$ i;i(?=nd$|ld$) I;i(?=[aou]) i;i(?=gn$) I;i(?=[bdlmntv][ei]) ɪ;i ɪ
		(?<=t|s)o(?=ns$) ə;o(?=[bcdfgklmnpstvz]es?$) O;o$ O;os$ Oz;o(?=ll$|ld|st$) O;o(?=[bcdfgklmnptv][aiouy]) O;o(?=e$) O;o ɑ
		u(?=[bcdfgklmnpstvz]es?$) u;u$ u;u(?=[bcdfgklmnptv][aiou]) u;u ʌ
		^y(?=[aeiou]) j;y(?=[aeiou]) j;^[^aeiou]*y$ I;y$ i;y ɪ
		(?<=[aeiouy])s(?=[aeiouy](?!$)) z;(?<=[aeiouybdgmnrlv])s$ z;ss s;s s;r ɹ;h(?=[aeiouy]) h;h 
		b b;d d;f f;k k;l l;m m;n n;p p;t t;v v;w(?=[aeiouy]) w;w ;z z
	""".trim().split(';', '\n').map { it.trim('\t') }.filter { it.isNotBlank() }
		.map { rule -> Regex(rule.substringBefore(' ').trim()) to rule.substringAfter(' ', "").trim() }

	fun of(name: String): String {
		val sounds = StringBuilder()
		var i = 0
		while (i < name.length) {
			if (i > 0 && name[i] == name[i - 1] && name[i] !in "aeiouy" && !(name[i] == 'c')) { i++; continue }
			// Bounds that look outside let a rule see what stands before and after
			val hit = rules.firstNotNullOfOrNull { (letters, sound) ->
				val matcher = letters.toPattern().matcher(name).region(i, name.length).useTransparentBounds(true).useAnchoringBounds(false)
				if (matcher.lookingAt() && matcher.end() > i) matcher.end() to sound else null
			}
			if (hit == null) i++ else { sounds.append(hit.second); i = hit.first }
		}
		return stress(sounds)
	}

	/** On the first syllable, or the third from the end of a long word. */
	private fun stress(sounds: StringBuilder): String {
		val vowels = sounds.indices.filter { sounds[it] in SOUNDED && !(sounds[it] == 'ə' && it > 0 && sounds[it - 1] == 'I') }
		if (vowels.isEmpty()) return sounds.toString()
		val strong = vowels.filter { sounds[it] !in "əᵊᵻ" }.ifEmpty { vowels }
		val at = if (vowels.size < 4) strong.first() else strong.lastOrNull { it <= vowels[vowels.size - 3] } ?: strong.first()
		return sounds.insert(at, 'ˈ').toString()
	}
}
