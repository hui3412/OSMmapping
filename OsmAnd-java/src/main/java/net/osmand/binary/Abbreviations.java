package net.osmand.binary;

import net.osmand.search.core.SearchPhrase;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;


public class Abbreviations {

    private Abbreviations() {
    }

    private static final Map<String, String> abbreviations = new HashMap<>();
	private static final Set<String> conjunctions = new TreeSet<>();

	// The new search reads these from rules_fr.xml and rules_fr_CA.xml
	private static final Map<String, String> frenchStreets = Map.ofEntries(
			Map.entry("av", "Avenue"), Map.entry("ave", "Avenue"),
			Map.entry("boul", "Boulevard"), Map.entry("boulv", "Boulevard"), Map.entry("blvd", "Boulevard"),
			Map.entry("bvd", "Boulevard"), Map.entry("bd", "Boulevard"),
			Map.entry("ch", "Chemin"), Map.entry("chem", "Chemin"), Map.entry("rte", "Route"),
			Map.entry("mtee", "Montée"), Map.entry("pl", "Place"));

	private static void addDirectionWord(String key, String full) {
		abbreviations.put(key, full);
	}

	private static void addStreetStatus(String key, String full) {
		abbreviations.put(key, full);
	}

	private static void addConjunction(String key) {
		conjunctions.add(key);
	}

	static {
		// articles
		addConjunction("the");
		addConjunction("de");
		addConjunction("du");
		addConjunction("der");
		addConjunction("den");
		addConjunction("die");
		addConjunction("das");
		addConjunction("la");
		addConjunction("le");
		addConjunction("el");
		addConjunction("il");
		addConjunction("of");

		// and
		addConjunction("and");
		addConjunction("und");
		addConjunction("en");
		addConjunction("et");
		addConjunction("y");
		addConjunction("и");
		
		

		// direction
		addDirectionWord("e", "East");
		addDirectionWord("w", "West");
		addDirectionWord("s", "South");
		addDirectionWord("n", "North");
		addDirectionWord("sw", "Southwest");
		addDirectionWord("se", "Southeast");
		addDirectionWord("nw", "Northwest");
		addDirectionWord("ne", "Northeast");

		// street status
		addStreetStatus("ln", "Lane");
		addStreetStatus("dr", "Drive");
		addStreetStatus("rd", "Road");
		addStreetStatus("av", "Avenue");
		addStreetStatus("st", "Street"); // 2 values could be saint
		addStreetStatus("hwy", "Highway");
		addStreetStatus("blvd", "Boulevard");
	}

    // Indexing data
    public static String replaceAll(String phrase) {
        String[] words = phrase.split(SearchPhrase.DELIMITER);
        StringBuilder r = new StringBuilder();
        boolean changed = false;
        for (String w : words) {
            if (r.length() > 0) {
                r.append(SearchPhrase.DELIMITER);
            }
            String abbrRes = abbreviations.get(w.toLowerCase());
            if (abbrRes == null) {
                r.append(w);
            } else {
                changed = true;
                r.append(abbrRes);
            }
        }
        return changed ? r.toString() : phrase;
    }
    
	// search-v1
    public static Map<String, String> getAbbreviations() {
		return abbreviations;
	}

	// search v-1
    public static String replace(String word) {
        String value = abbreviations.get(word.toLowerCase());
        return value != null ? value : word;
    }
    
	// search-v1, not for a word on its own, which may be the start of anything
	public static String replaceFrench(String phrase) {
		String[] words = phrase.split(" ", -1);
		if (phrase.trim().indexOf(' ') < 0) {
			return phrase;
		}
		for (int i = 0; i < words.length; i++) {
			String key = words[i].toLowerCase();
			String full = frenchStreets.get(key.endsWith(".") ? key.substring(0, key.length() - 1) : key);
			// two letters still being typed may begin a name, as in "rue ch" for Charlevoix
			boolean halfTyped = i == words.length - 1 && key.length() == 2 && full != null && full.toLowerCase().startsWith(key);
			if (full != null && !halfTyped) {
				words[i] = full;
			}
		}
		return String.join(" ", words);
	}

    // search-v1
	public static boolean isConjunction(String lowerCase) {
		return conjunctions.contains(lowerCase);
	}
	
    
}
