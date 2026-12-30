package com.lagradost.cloudstream3.remote.dlna

/**
 * One TV found on the local network that can be sent a stream: the address of its description, and
 * the two control URLs a cast needs.
 *
 * [avTransportControlUrl] plays, pauses, seeks and reports where the stream is;
 * [renderingControlControlUrl] is the TV's volume and is null on the sets that do not offer it.
 * Both are absolute, resolved against [location] when the description was read.
 */
data class DlnaDevice(
    val udn: String,
    val friendlyName: String,
    val modelName: String?,
    val location: String,
    val avTransportControlUrl: String,
    val renderingControlControlUrl: String?,
    /**
     * The set's own description of its RenderingControl service, where it states the range its
     * volume may take. Null on a set that named no description.
     */
    val renderingControlScpdUrl: String? = null,
) {
    // The search only keeps renderers - a device with no AVTransport service is dropped - so every
    // device here is one that can be sent an episode.
    val id: String get() = udn

    val name: String get() = friendlyName

    val isTV: Boolean get() = true
}
