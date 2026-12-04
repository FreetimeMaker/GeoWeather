package com.freetime.geoweather

import android.graphics.Color
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders.*
import androidx.wear.protolayout.ModifiersBuilders.Modifiers
import androidx.wear.protolayout.ModifiersBuilders.Padding
import androidx.wear.protolayout.ResourceBuilders.Resources
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.TimelineBuilders.TimelineEntry
import androidx.wear.tiles.RequestBuilders.ResourcesRequest
import androidx.wear.tiles.RequestBuilders.TileRequest
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.future.future

class WeatherTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onTileRequest(
        requestParams: TileRequest,
    ): ListenableFuture<Tile> = tileFuture {
        WeatherTileSync.refresh(this@WeatherTileService)
        WeatherTileSync.refreshForecast(this@WeatherTileService)
        val location = WeatherTileSnapshot.read(this@WeatherTileService)
        val now = System.currentTimeMillis()
        val content =
            Column.Builder()
                .setWidth(
                    dp(
                        (requestParams.deviceConfiguration.screenWidthDp *
                                0.72f)
                            .coerceIn(100f, 180f),
                    ),
                )
                .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER)

        when {
            location == null ->
                content.addContent(
                    tileText(
                        getString(R.string.weather_tile_sync_required),
                        15f,
                        3,
                    ),
                )
            location.name == null ->
                content.addContent(
                    tileText(
                        getString(R.string.weather_tile_pick_location),
                        15f,
                        3,
                    ),
                )
            location.temperature == null -> {
                content.addContent(tileText(location.name, 15f))
                content.addContent(
                    tileText(
                        getString(R.string.weather_tile_unavailable),
                        14f,
                        2,
                    ),
                )
            }
            else -> {
                val code = location.code
                val temperature = location.temperature
                content.addContent(tileText(location.name, 15f))
                content.addContent(
                    tileText("${weatherSymbol(code)} $temperature", 25f),
                )
                content.addContent(
                    tileText(
                        getString(WeatherCodes.getStringResource(code)),
                        14f,
                        2,
                    ),
                )
                if (
                    location.nextHourPrecipitation != null &&
                        now < location.nextHourStartsAt
                ) {
                    content.addContent(
                        tileText(
                            getString(
                                R.string.weather_tile_precipitation,
                                location.nextHourPrecipitation,
                            ),
                            13f,
                            2,
                        ),
                    )
                }
                if (now - location.updatedAt >= FRESHNESS_MS) {
                    content.addContent(
                        tileText(getString(R.string.weather_tile_saved), 12f),
                    )
                }
            }
        }
        val layout =
            Layout.Builder()
                .setRoot(
                    Box.Builder()
                        .setWidth(expand())
                        .setHeight(expand())
                        .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER)
                        .setVerticalAlignment(VERTICAL_ALIGN_CENTER)
                        .addContent(content.build())
                        .build(),
                )
                .build()
        Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setFreshnessIntervalMillis(FRESHNESS_MS)
            .setTileTimeline(
                Timeline.Builder()
                    .addTimelineEntry(
                        TimelineEntry.Builder().setLayout(layout).build(),
                    )
                    .build(),
            )
            .build()
    }

    override fun onTileResourcesRequest(
        requestParams: ResourcesRequest,
    ): ListenableFuture<Resources> = tileFuture {
        Resources.Builder().setVersion(RESOURCES_VERSION).build()
    }

    private fun <T> tileFuture(
        block: suspend CoroutineScope.() -> T,
    ): ListenableFuture<T> = CallbackToFutureAdapter.getFuture { completer ->
        val future = scope.future(block = block)
        completer.addCancellationListener(
            { future.cancel(false) },
            { it.run() },
        )
        future.whenComplete { value, failure ->
            when {
                future.isCancelled -> completer.setCancelled()
                failure != null -> completer.setException(failure)
                else -> completer.set(value)
            }
        }
        "GeoWeather Wear OS tile request"
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun tileText(text: String, size: Float, lines: Int = 1) =
        Text.Builder()
            .setText(text)
            .setMaxLines(lines)
            .setMultilineAlignment(TEXT_ALIGN_CENTER)
            .setOverflow(TEXT_OVERFLOW_ELLIPSIZE)
            .setFontStyle(
                FontStyle.Builder()
                    .setSize(sp(size))
                    .setColor(argb(Color.WHITE))
                    .build(),
            )
            .setModifiers(
                Modifiers.Builder()
                    .setPadding(Padding.Builder().setBottom(dp(3f)).build())
                    .build(),
            )
            .build()

    private fun weatherSymbol(code: Int): String =
        when (code) {
            0 -> "☀️"
            1,
            2 -> "⛅"
            3 -> "☁️"
            45,
            48 -> "🌫️"
            in 51..67,
            in 80..82 -> "🌧️"
            in 71..77,
            85,
            86 -> "❄️"
            95,
            96,
            99 -> "⛈️"
            else -> ""
        }

    private companion object {
        const val RESOURCES_VERSION = "1"
        const val FRESHNESS_MS = 30 * 60 * 1000L
    }
}
