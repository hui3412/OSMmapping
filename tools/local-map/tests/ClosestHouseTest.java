import java.util.List;

import net.osmand.binary.Abbreviations;
import net.osmand.data.Building;
import net.osmand.data.City;
import net.osmand.data.Street;
import net.osmand.search.core.ClosestHouse;
import net.osmand.search.core.PastedAddress;
import net.osmand.search.rules.SearchModDictionary;
import net.osmand.search.rules.SearchModRules;
import net.osmand.util.LocationParser;
import net.osmand.util.LocationParser.ParsedOpenLocationCode;

/** The closest house when a number is not on the map, and the short words for streets in Québec. */
public class ClosestHouseTest {

	private static int failed;

	public static void main(String[] args) {
		check("32", "30", "30", "31", "44");
		check("32", "31", "31", "10", "50");
		check("32", "34", "31", "34");
		check("32", "30-34", "29", "30-34", "33");
		check("101", "151", "5180-101", "151");
		check("4951", "4949", "4949", "5180-101", "5055");
		check("1235b", "1234", "1234", "1300");
		check("apt 5 1234", "1230", "4", "1230");
		check("99999", null, "100", "5000");
		check("laurier", null, "30");
		check("32", null);

		french("1234 av Laurier", "1234 Avenue Laurier");
		french("laurier ave", "laurier Avenue");
		french("rue ch", "rue ch");
		french("parc pl", "parc pl");
		french("ch. des Ormes ", "Chemin des Ormes ");
		french("ch ", "ch ");

		SearchModDictionary quebec = SearchModRules.forSearch().dictionaryForMap("Canada_quebec_montreal_northamerica");
		form(quebec, "av", "Avenue");
		form(quebec, "ave", "Avenue");
		form(quebec, "boul", "Boulevard");
		form(quebec, "blvd", "Boulevard");
		form(quebec, "bd", "Boulevard");
		form(quebec, "ch", "Chemin");
		form(quebec, "st", "Saint");
		form(quebec, "st", "Street");
		form(quebec, "o", "Ouest");
		form(quebec, "w", "Ouest");
		pasted("845 Rue Sherbrooke O, Montréal, QC H3A 0G4, Canada", "845 Rue Sherbrooke O, Montréal");
		pasted("5199 Sherbrooke St E, Montreal, Quebec H1T 3X2", "5199 Sherbrooke St E, Montreal");
		pasted("3895 boul st-laurent, montreal h2w1x9", "3895 boul st-laurent, montreal");
		pasted("12 rue Saint-Jean, Québec", "12 rue Saint-Jean, Québec");
		pasted("1000 rue Sherbrooke\nMontréal QC H3A 3R3\nCanada", "1000 rue Sherbrooke, Montréal");
		pasted("H2X 1Y4", "H2X 1Y4");
		pasted("45,5017, -73,5673", "45,5017, -73,5673");
		pasted("rue du Canada", "rue du Canada");
		ParsedOpenLocationCode code = LocationParser.parseOpenLocationCode("GC3H+XX, Montréal");
		if (code == null || !"GC3H+XX".equals(code.getCode()) || !"Montréal".equals(code.getPlaceName())) {
			failed++;
			System.out.println("FAIL plus code followed by a comma");
		}
		if (failed > 0) {
			System.exit(1);
		}
		System.out.println("OK");
	}

	private static void check(String typed, String expected, String... houses) {
		Street street = new Street(City.createPostcode("x"));
		for (String h : houses) {
			Building b = new Building();
			b.setName(h);
			b.setLocation(45.5, -73.5);
			street.addBuilding(b);
		}
		ClosestHouse found = ClosestHouse.find(street, typed);
		String name = found == null ? null : found.name();
		if (expected == null ? name != null : !expected.equals(name)) {
			failed++;
			System.out.println("FAIL " + typed + " of " + List.of(houses) + ": " + name + " instead of " + expected);
		}
	}

	private static void french(String typed, String expected) {
		String read = Abbreviations.replaceFrench(typed);
		if (!expected.equals(read)) {
			failed++;
			System.out.println("FAIL " + typed + " is read as " + read + " instead of " + expected);
		}
	}

	private static void pasted(String query, String searched) {
		if (!searched.equals(PastedAddress.withoutMailParts(query))) {
			failed++;
			System.out.println("FAIL " + query + " is searched as " + PastedAddress.withoutMailParts(query));
		}
	}

	private static void form(SearchModDictionary words, String word, String full) {
		if (words.getQueryForms(word).stream().noneMatch(f -> f.word().equalsIgnoreCase(full))) {
			failed++;
			System.out.println("FAIL " + word + " is not " + full + ": " + words.getQueryForms(word));
		}
	}
}
