package net.osmand.plus.backtrack

import net.osmand.data.LatLon
import net.osmand.plus.OsmandApplication
import net.osmand.plus.myplaces.favorites.FavoritesListener
import net.osmand.plus.plugins.PluginsHelper
import net.osmand.plus.plugins.parking.ParkingPositionPlugin

/** Keeps the parked car the same here and in OsmAnd's "Parking position", as [ParkingJoin] decides. Main thread only. */
class ParkingLink(private val app: OsmandApplication, private val helper: BacktrackHelper) : FavoritesListener {

	/** The change comes from here, so it needs no answer. */
	private var writing = false

	/** OsmAnd keeps its spot as a favorite too. Before those are read, writing one would lose the others. */
	override fun onFavoritesLoaded() = sync()

	private fun plugin(): ParkingPositionPlugin? = PluginsHelper.getPlugin(ParkingPositionPlugin::class.java)

	private fun other(): ParkedCar? {
		val plugin = plugin() ?: return null
		val spot = plugin.parkingPosition ?: return null
		return ParkedCar(maxOf(plugin.startParkingTime, 0L), spot.latitude, spot.longitude, true,
			if (plugin.parkingType) maxOf(plugin.parkingTime, 0L) else 0L)
	}

	/** Call after either of them changed. */
	fun sync() {
		if (writing || plugin() == null || !app.favoritesHelper.isFavoritesLoaded) return
		helper.background {
			val last = helper.store.lastParked(false)
			val first = helper.store.state(JOINED) == null
			val car = helper.car
			app.runInUIThread {
				if (car != helper.car) sync() else {
					follow(ParkingJoin.decide(car, last, other(), PluginsHelper.isActive(ParkingPositionPlugin::class.java), first), car)
					if (first) helper.background { helper.store.saveState(mapOf(JOINED to "1")) }
				}
			}
		}
	}

	private fun follow(step: ParkingJoin.Step, car: ParkedCar?) {
		when (step) {
			ParkingJoin.Step.NOTHING -> Unit
			ParkingJoin.Step.ADOPT -> other()?.let { helper.adopt(if (it.time > 0) it else it.copy(time = System.currentTimeMillis())) }
			ParkingJoin.Step.WRITE -> write(car)
		}
	}

	private fun write(car: ParkedCar?) {
		val plugin = plugin() ?: return
		writing = true
		try {
			if (car == null) {
				plugin.clearParkingPosition()
				return
			}
			val moved = other()?.isNear(car, 20.0) != true
			plugin.setParkingPosition(car.lat, car.lon)
			plugin.setParkingType(car.meter > 0)
			if (car.meter > 0) plugin.setParkingTime(car.meter)
			plugin.setParkingPickupDate(car.time)
			if (moved) plugin.addOrRemoveParkingEvent(false)
			app.favoritesHelper.setParkingPoint(LatLon(car.lat, car.lon), null, plugin.parkingTime, plugin.isParkingEventAdded)
		} finally {
			writing = false
		}
	}

	/** The car was removed in OsmAnd's own page. */
	fun onCleared() {
		if (!writing && helper.car != null) helper.unpark(false) {}
	}

	/** All history was deleted, and with it what is known about the last car. */
	fun onHistoryCleared() {
		if (other() != null) write(null)
	}

	companion object {
		const val JOINED = "parking_joined"
	}
}
