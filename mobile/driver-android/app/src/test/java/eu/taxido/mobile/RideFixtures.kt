package eu.taxido.mobile

import eu.taxido.mobile.feature.offers.DriverOperation
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

object RideFixtures {
    private val f = DriverFixtures
    val nextBooking = UUID.fromString("23e4567e-e89b-12d3-a456-426614174005")
    val arrived = f.time.plusSeconds(1)
    val started = f.time.plusSeconds(2)
    val completed = f.time.plusSeconds(3)
    val routeExpiresAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(29 * 86_400L)
    fun ride(status: String = "ASSIGNED", booking: UUID = f.booking): String =
        """{"bookingId":"$booking","status":"$status","arrivedAt":${if (status == "ASSIGNED") "null" else "\"$arrived\""},"startedAt":${if (status == "IN_PROGRESS") "\"$started\"" else "null"},"driverId":"${f.driver}","vehicleId":"${f.vehicle}","stops":[{"position":0,"kind":"PICKUP","latitude":48.123456,"longitude":17.123456,"routeExpiresAt":"$routeExpiresAt"},{"position":1,"kind":"VIA","latitude":48.234567,"longitude":17.234567,"routeExpiresAt":"$routeExpiresAt"},{"position":2,"kind":"DROPOFF","latitude":48.4,"longitude":17.4,"routeExpiresAt":"$routeExpiresAt"}]}"""
    fun contact(booking: UUID = f.booking, name: String = "Synthetic I22") = """{"bookingId":"$booking","customer":{"name":"$name","phoneNumber":"+421900000001"}}"""
    fun completion(booking: UUID = f.booking) = """{"bookingId":"$booking","status":"COMPLETED","arrivedAt":"$arrived","startedAt":"$started","completedAt":"$completed","driverId":"${f.driver}","vehicleId":"${f.vehicle}","completed":true}"""
    fun intent(operation: DriverOperation = DriverOperation.COMPLETE, booking: UUID = f.booking) = f.intent(operation).copy(bookingId = booking)
}
