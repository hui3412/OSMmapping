package net.osmand.search.core.spatial;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.osmand.data.Amenity;
import net.osmand.data.Building;
import net.osmand.data.City;
import net.osmand.data.LatLon;
import net.osmand.data.Street;
import net.osmand.search.core.ClosestHouse;
import net.osmand.search.core.SearchPhrase;
import net.osmand.search.core.SearchResult;
import net.osmand.search.core.spatial.SpatialSearchResult.SpatialSearchResultRef;
import net.osmand.search.core.spatial.SpatialSearchToken.NameIndexAtom;
import net.osmand.util.MapUtils;
import net.osmand.util.SearchAlgorithms;

/** "32 avenue Laurier" when the map has only 30: the closest houses of the streets found. */
final class ClosestHouses {

	private static final int LIMIT = 3;
	private static final int FULL_WORD_LETTERS = 3;

	private static final int OTHER_TOWN = 10_000;
	// "Boulevard ... Ouest" is the same street, not a longer name
	private static final Set<String> NOT_NAME = Set.of("est", "ouest", "nord", "sud", "east", "west", "north", "south",
			"rue", "avenue", "boulevard", "boul", "chemin", "street", "road");

	private ClosestHouses() {
	}

	private record Found(SpatialSearchResult in, Street street, ClosestHouse house, String typed) {
	}

	/** Not where the house itself was found, unless that one is in another town or its street has a longer name than asked. */
	static List<SearchResult> find(SearchPhrase phrase, List<SpatialSearchResult> results) {
		int words = 0;
		LatLon here = phrase.getSettings().getOriginalLocation();
		double exact = Double.MAX_VALUE;
		int exactWords = Integer.MAX_VALUE;
		// words of a street's name that were not typed
		int fewestMissing = Integer.MAX_VALUE;
		for (SpatialSearchResult r : results) {
			if (isExact(r) && namesStreet(r)) {
				exact = Math.min(exact, distance(here, r.getLatLon()));
				exactWords = Math.min(exactWords, nameLength(r));
			}
			words = Math.max(words, r.parent.tCount);
		}
		for (SpatialSearchResult r : results) {
			if (r.parent.tCount == words) {
				fewestMissing = Math.min(fewestMissing, missingWords(r));
			}
		}
		List<Found> found = new ArrayList<>();
		for (SpatialSearchResult r : results) {
			// a result that leaves out a word of the query is another street
			// "3000 st denis" is not on Denis-Diderot while there is a Saint-Denis
			Found f = r.parent.tCount == words && missingWords(r) <= fewestMissing ? find(r) : null;
			if (f != null && (distance(here, f.house.location()) < exact - OTHER_TOWN || nameLength(r) < exactWords)) {
				found.add(f);
			}
		}
		// stable: the best streets were first
		found.sort(Comparator.comparingInt(f -> f.house.cost()));
		List<SearchResult> closest = new ArrayList<>();
		Set<String> names = new HashSet<>();
		for (Found f : found) {
			if (closest.size() < LIMIT && names.add(f.house.name() + " " + baseName(f.street))) {
				SearchResult result = f.house.toResult(phrase, f.street, f.typed);
				result.spatialResult = f.in;
				result.priority = SpatialTextSearchAPI.SEARCH_PRIORITY;
				result.priorityDistance = 1;
				City city = SpatialTextSearchAPI.getSpatialCity(f.in.getObjects());
				if (city != null) {
					SearchResult parent = new SearchResult(phrase);
					parent.relatedObject = city;
					parent.localeRelatedObjectName = city.getName(phrase.getSettings().getLang(),
							phrase.getSettings().isTransliterate());
					result.parentSearchResult = parent;
				}
				closest.add(result);
			}
		}
		return closest;
	}

	/** How many results at the top are the house that was asked for. */
	static int countExact(List<SpatialSearchResult> results) {
		int count = 0;
		while (count < results.size() - 1 && isExact(results.get(count))) {
			count++;
		}
		return count;
	}

	private static Found find(SpatialSearchResult r) {
		if (hasPlace(r) || isHalfTyped(r)) {
			return null;
		}
		StringBuilder typed = new StringBuilder();
		Street street = null;
		List<NameIndexAtom> atoms = r.getAtoms();
		for (int i = 0; i < atoms.size(); i++) {
			NameIndexAtom atom = atoms.get(i);
			if (atom.isBuilding() && atom.bldObject == null && atom.object instanceof Street s) {
				street = s;
				typed.append(r.parent.tokens[i].wordNoDot).append(' ');
			}
		}
		ClosestHouse house = street == null ? null : ClosestHouse.find(street, typed.toString());
		return house == null ? null : new Found(r, street, house, typed.toString());
	}

	private static boolean isExact(SpatialSearchResult r) {
		return r.getMainObject() instanceof Building && !hasPlace(r) && (r.surplusWords >= 0 || !leavesNumber(r));
	}

	/** Not just a letter is left over, such as the "o" of "845 sherbrooke o". */
	private static boolean leavesNumber(SpatialSearchResult r) {
		List<NameIndexAtom> atoms = r.getAtoms();
		for (int i = 0; i < atoms.size(); i++) {
			NameIndexAtom atom = atoms.get(i);
			if (atom.isBuilding() && atom.bldObject == null
					&& r.parent.tokens[i].wordNoDot.chars().anyMatch(Character::isDigit)) {
				return true;
			}
		}
		return false;
	}

	/** "32 av l" or "32 rue": no word of the name of a street yet. */
	private static boolean isHalfTyped(SpatialSearchResult r) {
		List<NameIndexAtom> atoms = r.getAtoms();
		for (int i = 0; i < atoms.size(); i++) {
			NameIndexAtom atom = atoms.get(i);
			SpatialSearchToken t = r.parent.tokens[i];
			// "avenue", "st" and "ouest" have other forms, a name has none
			if (atom.isStreet() && t.wordNoDot.length() > 1 && t.localeRules(atom.locale).prefixMatch == null) {
				return false;
			}
		}
		return true;
	}

	private static double distance(LatLon a, LatLon b) {
		return a == null || b == null ? 0 : MapUtils.getDistance(a, b);
	}

	/** "32 Saint-Joseph" beside a bus stop called "Laurier" is not on Laurier. */
	private static boolean hasPlace(SpatialSearchResult r) {
		if (r.isPoiCategory()) {
			return true;
		}
		// "Place d'Armes" is "place darmes" here
		String street = String.join("", streetWords(r));
		for (SpatialSearchResultRef ref : r.objs) {
			if (ref.atom.object instanceof Amenity && !ref.tokens.stream().allMatch(t -> street.contains(t.wordNoDot.toLowerCase()))) {
				return true;
			}
		}
		return false;
	}

	private static List<String> streetWords(SpatialSearchResult r) {
		for (SpatialSearchResultRef ref : r.objs) {
			if (ref.atom.object instanceof Street street) {
				return List.of(SearchAlgorithms.alignChars(baseName(street).toLowerCase()).split("[^\\p{L}\\p{N}]+"));
			}
		}
		return List.of();
	}

	private static int missingWords(SpatialSearchResult r) {
		for (SpatialSearchResultRef ref : r.objs) {
			if (ref.atom.object instanceof Street) {
				return ref.otherWordsNotFound;
			}
		}
		return Integer.MAX_VALUE;
	}

	private static int nameLength(SpatialSearchResult r) {
		return (int) streetWords(r).stream().filter(w -> !NOT_NAME.contains(w)).count();
	}

	/** False when the last word is only the beginning of a word of the street: "17 elm" found 17 Elmwood. */
	private static boolean namesStreet(SpatialSearchResult r) {
		for (SpatialSearchResultRef ref : r.objs) {
			if (ref.atom.object instanceof Street) {
				List<String> words = streetWords(r);
				for (SpatialSearchToken t : ref.tokens) {
					String word = t.wordNoDot.toLowerCase();
					if (t.incomplete && word.length() >= FULL_WORD_LETTERS && SearchAlgorithms.letters(word) == word.length()
							&& !words.contains(word) && words.stream().anyMatch(w -> w.startsWith(word))) {
						return false;
					}
				}
			}
		}
		return true;
	}

	private static String baseName(Street street) {
		String name = street.getName();
		int i = name.indexOf('(');
		return i > 0 ? name.substring(0, i).trim() : name;
	}
}
