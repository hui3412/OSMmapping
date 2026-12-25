// Local Map's wording of the English prompts. JsTtsCommandPlayer reads this file right after OsmAnd's own
// voice/en/en_tts.js, so anything set here replaces what is there. Only for speech, not for recorded voices.
// WordSounds.kt guesses words that are in neither lexicon: for an exact sound add them to montreal-lexicon.txt.
// Checked by tools/local-map/tests/VoicePromptsTest.kt.

var osmandSetMode = setMode;
setMode = function(mode) {
	osmandSetMode(mode);
	dictionary["and_arrive_waypoint"] = "and pass a waypoint";
	dictionary["reached_waypoint"] = "You are passing a waypoint";
	dictionary["and_arrive_favorite"] = "and pass a favorite";
	dictionary["reached_favorite"] = "You are passing a favorite";
	dictionary["and_arrive_poi"] = "and pass a place of interest";
	dictionary["reached_poi"] = "You are passing a place of interest";
	dictionary["speed_camera"] = "speed camera";
	dictionary["location_lost"] = "GPS signal lost";
	dictionary["location_recovered"] = "GPS signal is back";
};

//// DISTANCE
var osmandDistance = distance;
distance = function(dist) {
	var text;
	if (metricConst == "nm-m" || metricConst == "nm-f") { // OsmAnd's script says "undefined" for these
		if (dist < 320) {
			var saved = metricConst;
			metricConst = saved == "nm-m" ? "km-m" : "mi-f";
			text = osmandDistance(dist); // both give the short unit up to here
			metricConst = saved;
		} else {
			var miles = dist / 1852;
			text = miles < 0.95 ? Math.round(miles * 10) + " tenths of a nautical mile"
				: miles < 1.5 ? "about 1 nautical mile"
				: (miles < 10 ? "about " : "") + Math.round(miles) + " nautical miles";
		}
	} else {
		text = osmandDistance(dist);
	}
	return text.replace(/^5 tenths of a /, "half a ").replace(/^1000 meters$/, "about 1 kilometer")
		.replace(/^(0|1) meters$/, "1 meter").replace(/^(0|1) yards$/, "1 yard").replace(/^0 feet$/, "a few feet");
};

//// START OF A ROUTE
function plural(number, unit) {
	return number + " " + unit + (number == 1 ? "" : "s");
}

function toNearest(number, step) {
	return Math.round(number / step) * step;
}

// One decimal below 2, halves below 10, then whole: "1.2", "4.5", "12"
function longUnits(number, unit) {
	number = number < 1.95 ? Math.round(number * 10) / 10 : number < 9.75 ? toNearest(number, 0.5) : Math.round(number);
	return number == 0.5 ? "half a " + unit : plural(number, unit);
}

function shortUnits(number, unit) {
	return Math.max(10, toNearest(number, number < 95 ? 10 : 50)) + " " + unit;
}

function trip_distance(dist) {
	switch (metricConst) {
		case "mi-f":
			return dist < 290 ? shortUnits(dist / 0.3048, "feet") : longUnits(dist / 1609.344, "mile");
		case "mi-y":
			return dist < 780 ? shortUnits(dist / 0.9144, "yards") : longUnits(dist / 1609.344, "mile");
		case "mi-m":
			return dist < 780 ? shortUnits(dist, "meters") : longUnits(dist / 1609.344, "mile");
		case "nm-f":
			return dist < 290 ? shortUnits(dist / 0.3048, "feet") : longUnits(dist / 1852, "nautical mile");
		case "nm-m":
			return dist < 780 ? shortUnits(dist, "meters") : longUnits(dist / 1852, "nautical mile");
		default:
			return dist < 975 ? shortUnits(dist, "meters") : longUnits(dist / 1000, "kilometer");
	}
}

// To the minute for half an hour, then to 5 minutes, half hours after 10 hours and whole hours after a day
function trip_time(seconds) {
	if (seconds < 60) {
		return "less than a minute";
	}
	var minutes = Math.round(seconds / 60);
	minutes = toNearest(minutes, minutes <= 30 ? 1 : minutes < 600 ? 5 : minutes < 1440 ? 30 : 60);
	var parts = [];
	if (minutes >= 1440) {
		parts.push(plural(Math.floor(minutes / 1440), "day"));
	}
	if (Math.floor(minutes / 60) % 24 > 0) {
		parts.push(plural(Math.floor(minutes / 60) % 24, "hour"));
	}
	if (minutes % 60 > 0) {
		parts.push(plural(minutes % 60, "minute"));
	}
	return "about " + parts.join(" and ");
}

route_new_calc = function(dist, seconds) {
	if (!(dist > 0)) {
		return "Your route is ready.";
	}
	return "Your trip is " + trip_distance(dist) + (seconds > 0 ? " and takes " + trip_time(seconds) : "") + ".";
};

route_recalc = function(dist, seconds) {
	if (!(dist > 0)) {
		return "Route recalculated.";
	}
	return "Route recalculated. " + trip_distance(dist) + " to go" + (seconds > 0 ? ", " + trip_time(seconds) : "") + ".";
};

//// ROADS: "autoroute 40" and "route 138" instead of only the number, and each number once
var AUTOROUTES = [5, 10, 13, 15, 19, 20, 25, 30, 31, 35, 40, 50, 55, 70, 73, 85, 440, 520, 540, 573, 610, 640, 720, 730, 740, 930, 955, 973];
var COMPASS = { "e": "est", "o": "ouest", "n": "nord", "s": "sud", "w": "west" };

function road_name(text) {
	var parts = /^(A |QC )?(\d{1,3})(?: +(\w+))?$/i.exec(text);
	if (!parts || parts[2] < 5 || (parts[3] && !/^([eonsw]|est|ouest|nord|sud|east|west|north|south)$/i.test(parts[3]))) {
		return text;
	}
	var number = Number(parts[2]);
	var kind = /^a/i.test(parts[1] || "") || AUTOROUTES.indexOf(number) >= 0 ? "autoroute " : number >= 100 && number < 400 ? "route " : "highway ";
	var side = parts[3] ? " " + (COMPASS[parts[3].toLowerCase()] || parts[3]) : "";
	return kind + number + side;
}

function road_names(text) {
	var names = String(text || "").split(/[,;]/), result = [];
	for (var i = 0; i < names.length; i++) {
		var name = names[i].replace(/^\s+|\s+$/g, "");
		if (name != "") {
			result.push(road_name(name));
		}
	}
	return result.join(", ");
}

function toward(place, first) {
	return place ? (first ? "" : " ") + dictionary["toward"] + " " + road_names(place) : "";
}

assemble_street_name = function(streetName) {
	var name = road_names(streetName["toStreetName"]);
	var ref = road_names(streetName["toRef"]);
	var number = /\d+/.exec(ref);
	if (name != "" && number && new RegExp("\\b" + number[0] + "\\b").test(name)) {
		ref = "";
	} else if (/^autoroute /.test(ref)) {
		name = name.replace(/^autoroute +/i, "");
	}
	return ref + (ref != "" && name != "" ? "; " : "") + name + toward(streetName["toDest"]);
};

function only_place(streetName) {
	return streetName["toDest"] && !streetName["toStreetName"] && !streetName["toRef"];
}

var osmandTurnStreet = turn_street;
turn_street = function(streetName) {
	return only_place(streetName) ? toward(streetName["toDest"], true) : osmandTurnStreet(streetName);
};

take_exit = function(turnType, dist, exitString, exitInt, streetName) {
	return (dist < 5 ? "" : "in " + distance(dist) + ", ") + getTurnType(turnType) + " and take exit " + exitString + take_exit_name(streetName);
};

take_exit_name = function(streetName) {
	var name = road_names(streetName["toStreetName"]);
	return name == "" && !streetName["toDest"] ? "" : ", " + name + toward(streetName["toDest"], name == "");
};

//// TURNS: a pause after each distance, and no "in 0 meters"
var osmandTurn = turn;
turn = function(turnType, dist, streetName) {
	return osmandTurn(turnType, dist < 5 ? -1 : dist, streetName);
};

make_ut = function(dist, streetName) {
	return (dist < 5 ? "" : "in " + distance(dist) + ", ") + dictionary["make_uturn"] + " " + turn_street(streetName);
};

prepare_make_ut = function(dist, streetName) {
	return "after " + distance(dist) + ", " + dictionary["make_uturn"] + " " + turn_street(streetName);
};

// Without a number the exit is unknown, or beyond the 17th
function take_nth_exit(exit, streetName) {
	return (nth(exit) == "" ? "take the exit " : "take the " + nth(exit) + " exit ") + turn_street(streetName);
}

roundabout = function(dist, angle, exit, streetName) {
	return dist == -1 ? take_nth_exit(exit, streetName)
		: (dist < 5 ? "" : "in " + distance(dist) + ", ") + "enter the roundabout, and " + take_nth_exit(exit, streetName);
};

prepare_roundabout = function(dist, exit, streetName) {
	return "after " + distance(dist) + ", enter a roundabout";
};

off_route = function(dist) {
	return "You are " + distance(dist) + " off the route";
};

//// PLACES: a pause before the name
function with_place(key, place) {
	return dictionary[key] + (place ? ", " + place : "");
}

and_arrive_destination = function(dest) { return with_place("and_arrive_destination", dest); };
reached_destination = function(dest) { return with_place("reached_destination", dest); };
and_arrive_intermediate = function(dest) { return with_place("and_arrive_intermediate", dest); };
reached_intermediate = function(dest) { return with_place("reached_intermediate", dest); };
and_arrive_waypoint = function(dest) { return with_place("and_arrive_waypoint", dest); };
reached_waypoint = function(dest) { return with_place("reached_waypoint", dest); };
and_arrive_favorite = function(dest) { return with_place("and_arrive_favorite", dest); };
reached_favorite = function(dest) { return with_place("reached_favorite", dest); };
and_arrive_poi = function(dest) { return with_place("and_arrive_poi", dest); };
reached_poi = function(dest) { return with_place("reached_poi", dest); };
