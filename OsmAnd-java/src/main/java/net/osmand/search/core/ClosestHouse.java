package net.osmand.search.core;

import java.util.Iterator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.osmand.data.Building;
import net.osmand.data.LatLon;
import net.osmand.data.Street;
import net.osmand.util.MapUtils;

/** The house of a street with the number closest to one that the map does not have. */
public record ClosestHouse(Building building, String name, LatLon location, int cost) {

	// The other side of the street counts as this many numbers further away
	private static final int OTHER_SIDE = 6;
	private static final int FARTHEST = 300;
	private static final int LIMIT = 3;
	private static final int OTHER_TOWN = 10_000;
	// "30-34" is several houses, "5180-101" is a flat
	private static final int LONGEST_RANGE = 100;
	private static final Pattern NUMBER = Pattern.compile("\\d{1,8}");

	/** Returns null when there is no number in the text or no house is reasonably close to it. */
	public static ClosestHouse find(Street street, String typed) {
		int number = longestNumber(typed);
		if (number <= 0) {
			return null;
		}
		ClosestHouse best = null;
		for (Building b : street.getBuildings()) {
			if (b.getLocation() == null || b.getName() == null) {
				continue;
			}
			best = closer(best, b, b.getName(), b.getLocation(), number);
			if (b.isInterpolation() && b.getName2() != null && b.getLatLon2() != null) {
				best = closer(best, b, b.getName2(), b.getLatLon2(), number);
			}
		}
		// Numbers are far apart along country roads, where they are high too
		return best != null && best.cost <= Math.max(FARTHEST, number / 20) ? best : null;
	}

	public SearchResult toResult(SearchPhrase phrase, Street street, String typed) {
		SearchResult result = new SearchResult(phrase);
		result.objectType = ObjectType.HOUSE;
		result.object = building;
		result.localeName = name;
		result.location = location;
		result.closestTo = String.valueOf(longestNumber(typed));
		result.relatedObject = street;
		result.localeRelatedObjectName = street.getName(phrase.getSettings().getLang(), phrase.getSettings().isTransliterate());
		result.preferredZoom = SearchCoreFactory.PREFERRED_BUILDING_ZOOM;
		return result;
	}

	/** search-v1: the closest houses are only of use where the house itself was not found, or only in another town. */
	public static void filter(List<SearchResult> results, SearchPhrase phrase) {
		LatLon here = phrase.getSettings().getOriginalLocation();
		double exact = Double.MAX_VALUE;
		int words = 0;
		for (SearchResult r : results) {
			if (r.objectType == ObjectType.HOUSE && r.closestTo == null) {
				exact = Math.min(exact, distance(here, r.location));
				// All words but the number
				words = Math.max(words, r.getFoundWordCount() - 1);
			} else if (r.objectType == ObjectType.STREET) {
				words = Math.max(words, r.getFoundWordCount());
			}
		}
		int count = 0;
		for (Iterator<SearchResult> it = results.iterator(); it.hasNext(); ) {
			SearchResult r = it.next();
			if (r.closestTo != null && (distance(here, r.location) >= exact - OTHER_TOWN
					// With fewer words it is another street, as for "31st Street"
					|| r.getFoundWordCount() < words || ++count > LIMIT)) {
				it.remove();
			}
		}
	}

	private static double distance(LatLon a, LatLon b) {
		return a == null || b == null ? 0 : MapUtils.getDistance(a, b);
	}

	private static ClosestHouse closer(ClosestHouse best, Building b, String name, LatLon location, int number) {
		int cost = cost(name, number);
		return best == null || cost < best.cost ? new ClosestHouse(b, name, location, cost) : best;
	}

	/** A house can have several numbers: "30-34" or "30;32". */
	private static int cost(String name, int number) {
		int best = Integer.MAX_VALUE;
		int first = -1;
		Matcher m = NUMBER.matcher(name);
		while (m.find()) {
			int n = Integer.parseInt(m.group());
			if (m.start() > 0 && name.charAt(m.start() - 1) == '-' && first >= 0) {
				if (n < first || n > first + LONGEST_RANGE) {
					continue;
				}
				if (first < number && number < n && first % 2 == number % 2) {
					return 0;
				}
			}
			first = n;
			best = Math.min(best, Math.abs(n - number) + (n % 2 == number % 2 ? 0 : OTHER_SIDE));
		}
		return best;
	}

	// "apt 5 1234": the flat is the shorter one
	private static int longestNumber(String text) {
		int best = -1;
		Matcher m = NUMBER.matcher(text);
		while (m.find()) {
			best = Math.max(best, Integer.parseInt(m.group()));
		}
		return best;
	}
}
