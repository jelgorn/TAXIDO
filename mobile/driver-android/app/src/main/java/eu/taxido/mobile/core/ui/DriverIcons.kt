package eu.taxido.mobile.core.ui

import eu.taxido.mobile.R

/**
 * The only place that maps a meaning to a drawable. All icons are Phosphor 2.1.1 (MIT):
 * Regular by default, Fill for the selected section and stop markers, Bold for driving actions, Duotone for empty states.
 * The logo, launcher, map markers and the driver position are product art and stay outside this list.
 */
object DriverIcons {
    // Main navigation: regular when idle, fill when selected.
    val drive = R.drawable.ph_steering_wheel_regular
    val driveSelected = R.drawable.ph_steering_wheel_fill
    val history = R.drawable.ph_clock_counter_clockwise_regular
    val historySelected = R.drawable.ph_clock_counter_clockwise_fill
    val earnings = R.drawable.ph_wallet_regular
    val earningsSelected = R.drawable.ph_wallet_fill
    val account = R.drawable.ph_user_circle_regular
    val accountSelected = R.drawable.ph_user_circle_fill

    // Controls
    val back = R.drawable.ph_arrow_left_regular
    val open = R.drawable.ph_caret_right_regular
    val refresh = R.drawable.ph_arrow_clockwise_regular
    val recenter = R.drawable.ph_gps_fix_regular
    val passwordVisible = R.drawable.ph_eye_regular
    val passwordHidden = R.drawable.ph_eye_slash_regular

    // Driving
    val slide = R.drawable.ph_caret_double_right_bold
    val call = R.drawable.ph_phone_bold
    val straight = R.drawable.ph_arrow_up_bold
    val turn = R.drawable.ph_arrow_bend_up_right_bold

    // Stops: a circle with an inner dot and a pin, so they differ without colour.
    val pickup = R.drawable.ph_radio_button_fill
    val destination = R.drawable.ph_map_pin_fill

    // States
    val online = R.drawable.ph_check_circle_regular
    val offlineShift = R.drawable.ph_power_regular
    val info = R.drawable.ph_info_regular
    val error = R.drawable.ph_warning_circle_regular
    val offline = R.drawable.ph_wifi_slash_regular
    val locationOff = R.drawable.ph_gps_slash_regular
    val confirmed = R.drawable.ph_check_circle_regular
    val selected = R.drawable.ph_check_bold

    // Empty states without an approved illustration
    val noOffers = R.drawable.ph_tray_duotone

    /** Small icon of system notifications; Android uses only its shape. */
    val notification = R.drawable.ph_car_profile_fill
}
