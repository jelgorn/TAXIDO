package eu.taxido.customer.core.ui.design

import eu.taxido.customer.R

/**
 * The only place that maps a meaning to an icon. Phosphor Icons 2.1.1 (MIT), original geometry, converted from the official
 * package. Regular by default, Fill for the active section and for marks that must read as solid, Duotone for empty and
 * error states. 20 dp in inputs and dense rows, 24 dp in controls, 28 dp in the main navigation; every touch target is 48 dp.
 * Not icons: logo, launcher, map markers, the driver arrow and vehicle photos.
 */
object TaxidoIcons {
    // Main navigation: regular and active
    val Home = R.drawable.ph_house_regular
    val HomeActive = R.drawable.ph_house_fill
    val Rides = R.drawable.ph_taxi_regular
    val RidesActive = R.drawable.ph_taxi_fill
    val Account = R.drawable.ph_user_regular
    val AccountActive = R.drawable.ph_user_fill
    // Actions
    val Back = R.drawable.ph_arrow_left_regular
    val Close = R.drawable.ph_x_regular
    val Forward = R.drawable.ph_caret_right_regular
    val Search = R.drawable.ph_magnifying_glass_regular
    val Swap = R.drawable.ph_arrows_down_up_regular
    val SignOut = R.drawable.ph_sign_out_regular
    val ShowPassword = R.drawable.ph_eye_regular
    val HidePassword = R.drawable.ph_eye_slash_regular
    // Map and places
    val MyLocation = R.drawable.ph_crosshair_simple_regular
    val ChooseOnMap = R.drawable.ph_map_trifold_regular
    val Place = R.drawable.ph_map_pin_regular
    // Inputs
    val Email = R.drawable.ph_envelope_simple_regular
    val Password = R.drawable.ph_lock_simple_regular
    val Phone = R.drawable.ph_phone_regular
    // Account
    val PersonalData = R.drawable.ph_identification_card_regular
    val Notifications = R.drawable.ph_bell_regular
    val NotificationStatusBar = R.drawable.ph_bell_fill
    val Settings = R.drawable.ph_gear_six_regular
    val Help = R.drawable.ph_question_regular
    // Ride and states
    val Car = R.drawable.ph_car_profile_regular
    val Success = R.drawable.ph_check_circle_regular
    /** Ends of a route everywhere outside the map: ring with a dot, small ring, pin. */
    val Pickup = R.drawable.ph_radio_button_fill
    val Via = R.drawable.ph_circle_bold
    val Destination = R.drawable.ph_map_pin_fill
    val Info = R.drawable.ph_info_regular
    val Warning = R.drawable.ph_warning_regular
    val Error = R.drawable.ph_warning_circle_regular
    val Refresh = R.drawable.ph_arrow_clockwise_regular
    val Star = R.drawable.ph_star_regular
    val StarChosen = R.drawable.ph_star_fill
    // Empty and error states without approved artwork
    val NoNotifications = R.drawable.ph_bell_slash_duotone
    val Offline = R.drawable.ph_wifi_slash_duotone
    val LoadFailed = R.drawable.ph_warning_circle_duotone
}
