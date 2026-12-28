package com.example.camerax86.video

/** Never both kinds at once: Android warns that they can work against each other. */
enum class Stabilisation(val label: String) {
    OFF("Off"),
    /** Moves the lens or the sensor. */
    OPTICAL("Optical"),
    /** Moves a crop of the picture, so less of it is left. Not every size supports it. */
    ELECTRONIC("Electronic")
}

/** Empty if there is nothing to choose. */
fun stabilisationsFor(optical: Boolean, electronic: Boolean): List<Stabilisation> = listOfNotNull(
    Stabilisation.OFF,
    Stabilisation.OPTICAL.takeIf { optical },
    Stabilisation.ELECTRONIC.takeIf { electronic }
).takeIf { it.size > 1 }.orEmpty()
