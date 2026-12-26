package net.osmand.plus.batterysaver

/** Whether the app should save power now. Cheap: it may be asked on every frame, from any thread. */
object BatterySaver {

	@Volatile
	private var on = false

	@JvmStatic
	fun isOn() = on
}
