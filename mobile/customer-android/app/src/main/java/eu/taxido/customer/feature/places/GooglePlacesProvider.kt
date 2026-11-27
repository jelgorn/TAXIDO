package eu.taxido.customer.feature.places

import android.content.Context
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Task
import com.google.android.libraries.places.api.Places
import com.google.android.libraries.places.api.model.AutocompleteSessionToken
import com.google.android.libraries.places.api.model.Place
import com.google.android.libraries.places.api.model.RectangularBounds
import com.google.android.libraries.places.api.net.FetchPlaceRequest
import com.google.android.libraries.places.api.net.FindAutocompletePredictionsRequest
import eu.taxido.customer.feature.route.Coordinates
import eu.taxido.customer.feature.route.RoutePoint
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

class GooglePlacesProvider(private val context: Context, private val key: String) : PlaceSearchProvider {
    override val configured get() = key.isNotEmpty()
    override val googleAttribution = true
    private class Session(val token: AutocompleteSessionToken) : PlaceSession
    override fun session(): PlaceSession = Session(AutocompleteSessionToken.newInstance())
    private fun client() = synchronized(this) {
        if (!configured) throw PlaceException(PlaceFailure.NOT_CONFIGURED)
        if (!Places.isInitialized()) Places.initializeWithNewPlacesApiEnabled(context, key, Locale.forLanguageTag("sk"))
        Places.createClient(context)
    }
    override suspend fun predictions(query: String, session: PlaceSession): List<PlaceSuggestion> {
        if (!configured) throw PlaceException(PlaceFailure.NOT_CONFIGURED)
        val cancellation = CancellationTokenSource()
        val request = FindAutocompletePredictionsRequest.builder().setQuery(query).setCountries("SK")
            // Slovakia search envelope, not an assertion of backend approved coverage.
            .setLocationBias(RectangularBounds.newInstance(LatLng(47.6, 16.8), LatLng(49.7, 22.7)))
            .setRegionCode("SK").setSessionToken((session as Session).token).setCancellationToken(cancellation.token).build()
        return await(cancellation) { client().findAutocompletePredictions(request) }.autocompletePredictions.map {
            PlaceSuggestion(it.placeId, it.getFullText(null).toString())
        }
    }
    override suspend fun details(suggestion: PlaceSuggestion, session: PlaceSession): RoutePoint {
        if (!configured) throw PlaceException(PlaceFailure.NOT_CONFIGURED)
        val cancellation = CancellationTokenSource()
        val request = FetchPlaceRequest.builder(suggestion.id, listOf(Place.Field.ID, Place.Field.LOCATION, Place.Field.FORMATTED_ADDRESS))
            .setSessionToken((session as Session).token).setCancellationToken(cancellation.token).build()
        val place = await(cancellation) { client().fetchPlace(request) }.place
        val location = place.location ?: throw PlaceException(PlaceFailure.INVALID_DETAILS)
        if (place.id != suggestion.id) throw PlaceException(PlaceFailure.INVALID_DETAILS)
        val coordinates = Coordinates.from(location.latitude, location.longitude) ?: throw PlaceException(PlaceFailure.INVALID_DETAILS)
        return RoutePoint(coordinates, suggestion.label, googlePlace = true, attributions = place.attributions.orEmpty(),
            formattedAddress = place.formattedAddress, placeId = place.id)
    }
    private suspend fun <T> await(cancellation: CancellationTokenSource, call: () -> Task<T>): T = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancellation.cancel() }
        try {
            call().addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
                .addOnFailureListener { error -> if (continuation.isActive) continuation.resumeWithException(PlaceException(
                    when ((error as? ApiException)?.statusCode) { 7 -> PlaceFailure.NETWORK; 15 -> PlaceFailure.TIMEOUT; 9010 -> PlaceFailure.QUOTA; else -> PlaceFailure.UNAVAILABLE })) }
                .addOnCanceledListener { continuation.cancel() }
        } catch (_: Exception) { if (continuation.isActive) continuation.resumeWithException(PlaceException(PlaceFailure.UNAVAILABLE)) }
    }
}
