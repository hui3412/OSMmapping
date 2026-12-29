package net.osmand.search.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** "845 Rue Sherbrooke O, Montréal, QC H3A 0G4, Canada", as copied from a mail or another map. */
public final class PastedAddress {

	private static final Pattern POSTAL = Pattern.compile("(?i)\\b[a-z]\\d[a-z] ?\\d[a-z]\\d\\b");
	// "Québec" is also a city, so it only counts as the province before a postal code
	private static final Pattern PROVINCE_WITH_POSTAL = Pattern.compile("(?iu)(?<!\\p{L})(qc|on|qu[eé]bec|ontario)(?!\\p{L})");
	private static final Pattern PROVINCE = Pattern.compile("(?i)^qc$");

	private PastedAddress() {
	}

	/** Without the postal code, province and country, which no street or town of the map has in its name. */
	public static String withoutMailParts(String query) {
		String[] parts = query.split("[,\n]");
		if (parts.length < 2) {
			return query;
		}
		boolean removed = false;
		List<String> kept = new ArrayList<>();
		kept.add(parts[0].trim());
		for (int i = 1; i < parts.length; i++) {
			String part = parts[i].trim();
			if (POSTAL.matcher(part).find()) {
				removed = true;
				part = PROVINCE_WITH_POSTAL.matcher(POSTAL.matcher(part).replaceAll("")).replaceAll("").trim();
			} else if (PROVINCE.matcher(part).matches() || part.equalsIgnoreCase("Canada")) {
				removed = true;
				continue;
			}
			if (!part.isEmpty()) {
				kept.add(part);
			}
		}
		// otherwise as typed: "45,5017, -73,5673" is also written with commas
		return removed ? String.join(", ", kept) : query;
	}
}
