package dev.trinity.core

/** Power state as measured by [PowerMonitor]. */
data class PowerState(
    val charging: Boolean,
    val batteryPercent: Int,
    val temperatureC: Float,
)

/**
 * Computes the roles a device actually takes from the roles the user wants and the current
 * power state. This is the core of portable mode (spec addendum, 5 Dec 2026):
 *  - docked (charging) or portable mode off: all wanted roles;
 *  - on battery with portable mode on: the device stays a voice satellite / standalone assistant,
 *    gives up the coordinator role and normally stops being an inference worker to save battery.
 *    It keeps local inference only if no other inference node is reachable and the battery is
 *    high enough, so that Trinity still answers when you carry the only phone out of the house.
 *  - overheating (>= [maxTempC]) always removes the inference role.
 */
object RolePolicy {
    fun effectiveRoles(
        wanted: Set<Role>,
        portableMode: Boolean,
        power: PowerState,
        otherInferenceOnline: Boolean,
        localInferenceMinBattery: Int,
        maxTempC: Float = 45f,
    ): Set<Role> {
        val roles = wanted.toMutableSet()
        val onBattery = !power.charging
        if (portableMode && onBattery) {
            roles.remove(Role.COORDINATOR)
            roles.remove(Role.API_HOST)
            val keepLocal = !otherInferenceOnline && power.batteryPercent >= localInferenceMinBattery
            if (!keepLocal) roles.remove(Role.INFERENCE_WORKER)
            roles.add(Role.VOICE_SATELLITE)
        }
        if (onBattery && power.batteryPercent in 0..14) {
            roles.remove(Role.INFERENCE_WORKER)
            roles.remove(Role.COORDINATOR)
        }
        if (power.temperatureC >= maxTempC) roles.remove(Role.INFERENCE_WORKER)
        return roles
    }

    /** Whether this device may currently act as coordinator. */
    fun coordinatorEligible(roles: Set<Role>) = Role.COORDINATOR in roles
}
