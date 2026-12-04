package com.freetime.geoweather

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
internal fun WatchWeatherScreen() {
    val context = LocalContext.current
    var snapshot by
        remember(context) { mutableStateOf(WeatherTileSnapshot.read(context)) }
    val sync =
        rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) {
            snapshot = WeatherTileSnapshot.read(context)
        }
    LaunchedEffect(context) {
        WeatherTileSync.refresh(context)
        WeatherTileSync.refreshForecast(context)
        snapshot = WeatherTileSnapshot.read(context)
    }
    val location = snapshot

    MaterialTheme(colorScheme = darkColorScheme()) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Box(contentAlignment = Alignment.Center) {
                Column(
                    modifier =
                        Modifier.widthIn(max = 200.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text =
                            location?.name ?: stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                    )
                    val temperature = location?.temperature
                    if (temperature != null && location != null) {
                        Text(
                            temperature,
                            style = MaterialTheme.typography.headlineMedium,
                        )
                        Text(
                            stringResource(
                                WeatherCodes.getStringResource(location.code),
                            ),
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            stringResource(R.string.weather_tile_saved),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    } else {
                        val message =
                            when {
                                location == null ->
                                    R.string.weather_tile_sync_required
                                location.name == null ->
                                    R.string.weather_tile_pick_location
                                else -> R.string.weather_tile_unavailable
                            }
                        Text(
                            stringResource(message),
                            textAlign = TextAlign.Center,
                        )
                    }
                    Button(
                        onClick = {
                            sync.launch(
                                Intent(
                                    context,
                                    WeatherTileSyncActivity::class.java,
                                ),
                            )
                        },
                    ) {
                        Text(
                            stringResource(R.string.weather_tile_sync),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}
