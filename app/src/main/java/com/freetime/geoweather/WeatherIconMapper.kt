package com.freetime.geoweather

import androidx.annotation.DrawableRes
import com.freetime.geoweather.R as Res
import kotlinx.datetime.*

object WeatherIconMapper {
    private var sunriseTime: LocalDateTime? = null
    private var sunsetTime: LocalDateTime? = null

    fun setSunTimes(sunrise: String, sunset: String) {
        try {
            sunriseTime =
                Instant.parse(sunrise)
                    .toLocalDateTime(TimeZone.currentSystemDefault())
            sunsetTime =
                Instant.parse(sunset)
                    .toLocalDateTime(TimeZone.currentSystemDefault())
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun isDaytime(): Boolean {
        val sunrise = sunriseTime ?: return true
        val sunset = sunsetTime ?: return true
        val now =
            Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
        return now > sunrise && now < sunset
    }

    @DrawableRes
    fun getWeatherIcon(code: Int, theme: String = "google"): Int =
        getWeatherIcon(code, isDaytime(), theme)

    @DrawableRes
    fun getWeatherIcon(
        code: Int,
        isDay: Boolean,
        theme: String = "google",
    ): Int {
        return when (code) {
            0 ->
                if (isDay) Res.drawable.google_clear_day
                else Res.drawable.google_clear_night
            1 ->
                if (isDay) Res.drawable.google_mostly_clear_day
                else Res.drawable.google_mostly_clear_night
            2 ->
                if (isDay) Res.drawable.google_partly_cloudy_day
                else Res.drawable.google_partly_cloudy_night
            3 -> Res.drawable.google_cloudy
            45,
            48 -> Res.drawable.google_fog
            51,
            53,
            55 -> Res.drawable.google_drizzle
            56,
            57,
            66,
            67 -> Res.drawable.icy
            61,
            63 ->
                if (isDay) Res.drawable.rain_with_cloudy_light
                else Res.drawable.rain_with_cloudy_dark
            65,
            82 -> Res.drawable.heavy_rain
            71,
            73 ->
                if (isDay) Res.drawable.snow_with_cloudy_light
                else Res.drawable.snow_with_cloudy_dark
            75,
            86 -> Res.drawable.heavy_snow
            77 -> Res.drawable.flurries
            80 ->
                if (isDay) Res.drawable.scattered_showers_day
                else Res.drawable.scattered_showers_night
            81 -> Res.drawable.showers_rain
            85 ->
                if (isDay) Res.drawable.scattered_snow_showers_day
                else Res.drawable.scattered_snow_showers_night
            95 -> Res.drawable.isolated_thunderstorms
            96,
            99 -> Res.drawable.strong_thunderstorms
            else ->
                if (isDay) Res.drawable.google_cloudy_with_sunny_light
                else Res.drawable.google_cloudy_with_sunny_dark
        }
    }
}
