package net.osmand.plus.search.places

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.ImageView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import net.osmand.osm.AbstractPoiType
import net.osmand.osm.PoiType
import net.osmand.plus.AppInitEvents
import net.osmand.plus.AppInitializeListener
import net.osmand.plus.AppInitializer
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.poi.PoiUIFilter
import net.osmand.plus.render.RenderingIcons
import net.osmand.plus.search.listitems.QuickSearchListItem
import java.text.Collator
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.Executors

/** Something that can be searched nearby: a place type, an OsmAnd group of types or a filter the user saved. */
class Place(val id: String, val name: String, @DrawableRes val icon: Int, val color: Int, val where: String, synonyms: String) {

	private val nameWords = PlaceCatalog.words(name)
	private val otherWords = PlaceCatalog.words(synonyms)

	/** How well it fits what was typed, the lowest first, or -1. */
	fun match(typed: String): Int = when {
		typed.isEmpty() || nameWords.startsWith(typed) -> 0
		nameWords.contains(" $typed") -> 1
		otherWords.startsWith(typed) || otherWords.contains(" $typed") -> 2
		else -> {
			val parts = typed.split(' ')
			if (parts.all { nameWords.contains(it) || otherWords.contains(it) }) 3 else -1
		}
	}
}

/** Place types under one title. A part without a title of its own is the rest of its group. */
class PlaceList(val key: String, val title: String, @DrawableRes val icon: Int, val color: Int, val places: List<Place>,
	val more: List<PlaceList>)

/** Every place type with its name and icon, made once in the background. */
class PlaceCatalog private constructor(private val version: String, val groups: List<PlaceList>) {

	/** Each place once, by name. */
	val all: List<Place> = groups.flatMap { group -> group.places + group.more.flatMap { it.places } }.distinctBy { it.id }

	companion object {

		private val executor = Executors.newSingleThreadExecutor { Thread(it, "places").apply { isDaemon = true } }
		private val accents = Regex("\\p{M}+")
		private val separators = Regex("[^\\p{L}\\p{N}]+")

		@Volatile
		private var cached: PlaceCatalog? = null
		private var buttons: List<Place>? = null

		fun words(text: String) =
			separators.replace(accents.replace(Normalizer.normalize(text, Normalizer.Form.NFD), ""), " ").trim().lowercase(Locale.ROOT)

		/** Gives the list at once when it is ready, and else later, on the main thread. */
		fun load(app: OsmandApplication, done: (PlaceCatalog) -> Unit) {
			cached?.takeIf { typesReady(app) && it.version == version(app) }?.let { return done(it) }
			whenTypesReady(app) { background(app, { catalog(app) }, done) }
		}

		/** The chosen buttons as shown last time, to have them on screen immediately. */
		fun lastButtons(): List<Place> = buttons ?: emptyList()

		/** While the app starts, gives the place types first, and once more when the other buttons are known too. */
		fun loadButtons(app: OsmandApplication, done: (List<Place>) -> Unit) {
			val show = { places: List<Place> ->
				buttons = places
				done(places)
			}
			val all = {
				background(app, {
					val own by lazy { ownFilters(app).associateBy { it.id } }
					PlaceButtons.ids(app).mapNotNull { button(app, it) ?: own[it] }
				}, show)
			}
			if (!app.isApplicationInitializing) return all()
			whenTypesReady(app) {
				background(app, { PlaceButtons.ids(app).map { button(app, it) } }) { places ->
					show(places.filterNotNull())
					if (null in places) whenStarted(app, all)
				}
			}
		}

		/** Filters the user saved in OsmAnd's Custom search. */
		fun loadOwnFilters(app: OsmandApplication, done: (List<Place>) -> Unit) =
			whenStarted(app) { background(app, { ownFilters(app) }, done) }

		private fun <T> background(app: OsmandApplication, work: () -> T, done: (T) -> Unit) =
			executor.execute { work().let { app.runInUIThread { done(it) } } }

		private fun whenStarted(app: OsmandApplication, start: () -> Unit) {
			if (app.isApplicationInitializing) app.appInitializer.addOnFinishListener { start() } else start()
		}

		/** The place types and their names are read first when the app starts, long before the maps. */
		private fun typesReady(app: OsmandApplication) = app.poiTypes.isInit && app.poiTypes.poiTranslator != null

		private fun whenTypesReady(app: OsmandApplication, start: () -> Unit) {
			if (typesReady(app)) return start()
			app.appInitializer.addListener(object : AppInitializeListener {
				private var started = false

				override fun onProgress(init: AppInitializer, event: AppInitEvents) {
					if (event == AppInitEvents.POI_TYPES_INITIALIZED) run(init)
				}

				override fun onFinish(init: AppInitializer) = run(init)

				private fun run(init: AppInitializer) {
					init.removeListener(this)
					if (!started) start()
					started = true
				}
			})
		}

		/** Changes with the language and when a map brings types that were not known before. */
		private fun version(app: OsmandApplication) =
			"${app.resources.configuration.locales[0]} ${app.poiTypes.categories.sumOf { it.poiTypes.size }}"

		private fun catalog(app: OsmandApplication): PlaceCatalog {
			val version = version(app)
			cached?.let { if (it.version == version) return it }
			val collator = Collator.getInstance()
			val made = HashMap<String, Place>()
			val groups = PlaceGroups.build(app.poiTypes).map { section ->
				val group = section.group
				val title = app.getString(title(group))
				fun place(type: PoiType, where: String) = made.getOrPut(type.keyName) { create(type, where) }
				PlaceList(group.name, title, PlaceGroups.find(app.poiTypes, "std_" + group.icon)?.let { icon(it) }
					?: R.drawable.mx_special_custom_category,
					color(group), section.main.map { place(it, title) }, section.more.map { part ->
						val name = part.name?.translation
						PlaceList(group.name + "/" + (part.name?.keyName ?: ""), name ?: app.getString(R.string.places_more), 0,
							color(group), part.types.map { place(it, name ?: title) }.sortedWith { a, b -> collator.compare(a.name, b.name) },
							emptyList())
					})
			}
			return PlaceCatalog(version, groups).also { cached = it }
		}

		private fun create(type: AbstractPoiType, where: String) = Place(PlaceGroups.id(type), type.translation, icon(type),
			color(PlaceGroups.groupOf(type)), where, type.synonyms + " " + type.keyName)

		/** A button with its short name. Null when it is a saved filter or no longer exists. */
		fun button(app: OsmandApplication, id: String): Place? {
			val type = PlaceGroups.find(app.poiTypes, id) ?: return null
			val name = PlaceButtons.shortName(id)
			return Place(id, if (name != 0) app.getString(name) else type.translation, icon(type),
				PlaceButtons.color(id) ?: color(PlaceGroups.groupOf(type)), "", "")
		}

		private fun ownFilters(app: OsmandApplication) = app.poiFilters.getUserDefinedPoiFilters(false).map {
			Place(it.filterId, it.name, QuickSearchListItem.getCustomFilterIconRes(it), OWN_COLOR, app.getString(R.string.places_my_filters), "")
		}

		/**
		 * The search behind a place. OsmAnd's own look-up by id would also add the type to the list of filters in Configure map,
		 * so a type gets a filter of its own here.
		 */
		fun filter(app: OsmandApplication, id: String): PoiUIFilter? {
			// the saved filters are still being read while the app starts
			if (!app.isApplicationInitializing) app.poiFilters.topDefinedPoiFilters.firstOrNull { it.filterId == id }?.let {
				it.removeUnsavedFilterByName()
				return it
			}
			return PlaceGroups.find(app.poiTypes, id)?.let { PoiUIFilter(it, app, "") }
		}

		private val OWN_COLOR = Color.rgb(0x58, 0x56, 0xD6)

		@DrawableRes
		private fun icon(type: AbstractPoiType): Int {
			val names = ArrayList<String?>()
			names.add(type.iconKeyName)
			if (type is PoiType) {
				names.add(type.osmTag + "_" + type.osmValue)
				names.add(type.osmTag)
				names.add(type.filter?.iconKeyName)
				names.add(type.category?.iconKeyName)
			}
			return names.firstOrNull { RenderingIcons.containsBigIcon(it) }?.let { RenderingIcons.getBigIconResourceId(it) }
				?: R.drawable.mx_special_custom_category
		}

		@StringRes
		private fun title(group: PlaceGroup) = when (group) {
			PlaceGroup.FOOD -> R.string.places_group_food
			PlaceGroup.SHOPPING -> R.string.places_group_shopping
			PlaceGroup.TRANSPORT -> R.string.places_group_transport
			PlaceGroup.CAR -> R.string.places_group_car
			PlaceGroup.BIKE -> R.string.places_group_bike
			PlaceGroup.OUTDOORS -> R.string.places_group_outdoors
			PlaceGroup.HEALTH -> R.string.places_group_health
			PlaceGroup.MONEY -> R.string.places_group_money
			PlaceGroup.SERVICES -> R.string.places_group_services
			PlaceGroup.EDUCATION -> R.string.places_group_education
			PlaceGroup.CULTURE -> R.string.places_group_culture
			PlaceGroup.SPORTS -> R.string.places_group_sports
			PlaceGroup.SLEEP -> R.string.places_group_sleep
			PlaceGroup.EMERGENCY -> R.string.places_group_emergency
			PlaceGroup.OTHER -> R.string.places_group_other
		}

		private fun color(group: PlaceGroup): Int = when (group) {
			PlaceGroup.FOOD -> 0xFFF0801A
			PlaceGroup.SHOPPING -> 0xFFD99A00
			PlaceGroup.TRANSPORT -> 0xFF1E7BE0
			PlaceGroup.CAR -> 0xFF4A6FA5
			PlaceGroup.BIKE -> 0xFF2FA34A
			PlaceGroup.OUTDOORS -> 0xFF3B8F4B
			PlaceGroup.HEALTH -> 0xFFE5484D
			PlaceGroup.MONEY -> 0xFF1F9E8F
			PlaceGroup.SERVICES -> 0xFF7D6AC8
			PlaceGroup.EDUCATION -> 0xFF9A6B45
			PlaceGroup.CULTURE -> 0xFFD0508A
			PlaceGroup.SPORTS -> 0xFF1A9CB8
			PlaceGroup.SLEEP -> 0xFF6A5ACD
			PlaceGroup.EMERGENCY -> 0xFFC9302C
			PlaceGroup.OTHER -> 0xFF7C7C83
		}.toInt()

		/** White icon on a coloured disc. */
		fun paint(app: OsmandApplication, view: ImageView, @DrawableRes icon: Int, color: Int) {
			view.background = GradientDrawable().apply {
				shape = GradientDrawable.OVAL
				setColor(color)
			}
			view.setImageDrawable(app.uiUtilities.getPaintedIcon(if (icon != 0) icon else R.drawable.mx_special_custom_category, Color.WHITE))
		}
	}
}

/** Which buttons are shown at the top of Search, in their order. */
object PlaceButtons {

	/** Saved when the user removed every button, because an empty list means the normal ones. */
	private const val NONE = "none"

	fun ids(app: OsmandApplication): List<String> =
		app.settings.PLACE_BUTTONS.stringsList?.filter { it.isNotEmpty() && it != NONE } ?: PlaceGroups.DEFAULT_BUTTONS

	fun save(app: OsmandApplication, ids: List<String>) {
		app.settings.PLACE_BUTTONS.setStringsList(when {
			ids == PlaceGroups.DEFAULT_BUTTONS -> null
			ids.isEmpty() -> listOf(NONE)
			else -> ids
		})
	}

	@StringRes
	fun shortName(id: String) = when (id) {
		"std_drinking_water" -> R.string.places_water
		"std_toilets" -> R.string.places_toilets
		"std_cafe_and_restaurant" -> R.string.places_food
		"std_shop_food" -> R.string.places_groceries
		"std_fuel" -> R.string.places_gas
		"std_charging_station" -> R.string.places_charging
		"std_parking" -> R.string.places_parking
		"std_bicycle_repair_station" -> R.string.places_bike_repair
		"std_pharmacy" -> R.string.places_pharmacy
		"std_atm" -> R.string.places_atm
		else -> 0
	}

	/** Own colours, so that the normal buttons are easy to tell apart. */
	fun color(id: String): Int? = when (id) {
		"std_drinking_water" -> 0xFF1E9BE8
		"std_toilets" -> 0xFF7D6AC8
		"std_cafe_and_restaurant" -> 0xFFF0801A
		"std_shop_food" -> 0xFFD99A00
		"std_fuel" -> 0xFF4A6FA5
		"std_charging_station" -> 0xFF2FA34A
		"std_parking" -> 0xFF1F6FEB
		"std_bicycle_repair_station" -> 0xFF3B8F4B
		else -> null
	}?.toInt()
}

/** The screen that opened the list of places. */
interface PlacePicker {
	fun onPlacePicked(id: String)
}
