package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Live weather (Open-Meteo, no API key), live device location (Android LocationManager + Geocoder),
 * and Google Maps navigation/directions helpers.
 */
internal class WeatherAndLocationTools(
  private val context: Context,
  private val onRequestLocationPermission: () -> Unit,
) {
  private val httpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(12, TimeUnit.SECONDS)
      .followRedirects(true)
      .build()
  }

  suspend fun getWeather(rawLocation: String): ToolExecutionResult {
    val locationQuery = rawLocation.trim()
    val target =
      if (locationQuery.isNotBlank()) {
        geocodePlace(locationQuery)
          ?: return ToolExecutionResult(
            "'$locationQuery' jagah nahi mili. Shehar, district ya desh ka naam saaf batao.",
            isError = true,
          )
      } else {
        when (val live = resolveLiveLocation()) {
          is LiveLocationResult.Success -> {
            val label = live.shortLabel.ifBlank { "Aapki current location" }
            GeoTarget(
              label = label,
              latitude = live.location.latitude,
              longitude = live.location.longitude,
            )
          }
          is LiveLocationResult.PermissionMissing -> {
            onRequestLocationPermission()
            return ToolExecutionResult(
              "Aapki location ka mausam batane ke liye Location permission chahiye. Screen par Allow dabao, ya jagah ka naam batao.",
              isError = true,
            )
          }
          is LiveLocationResult.Unavailable -> {
            return ToolExecutionResult(
              "${live.reason} Ya kisi shehar/desh ka naam bata do.",
              isError = true,
            )
          }
        }
      }

    return try {
      val json = fetchForecastJson(target.latitude, target.longitude)
      ToolExecutionResult(formatWeatherReport(target.label, json))
    } catch (e: Exception) {
      AppLog.e(TAG, "Weather fetch failed for ${target.label}", e)
      ToolExecutionResult(
        "Mausam ki jaankari laane me network dikkat aayi (${e.message ?: "error"}). Internet check karke dobara try karo.",
        isError = true,
      )
    }
  }

  suspend fun getCurrentLocation(): ToolExecutionResult {
    return when (val live = resolveLiveLocation()) {
      is LiveLocationResult.PermissionMissing -> {
        onRequestLocationPermission()
        ToolExecutionResult(
          "Location permission abhi nahi mili hai. Screen par aaye popup me Allow dabao, phir dobara poocho.",
          isError = true,
        )
      }
      is LiveLocationResult.Unavailable -> {
        ToolExecutionResult(live.reason, isError = true)
      }
      is LiveLocationResult.Success -> {
        val latStr = String.format(Locale.US, "%.5f", live.location.latitude)
        val lonStr = String.format(Locale.US, "%.5f", live.location.longitude)
        val accuracyM = if (live.location.hasAccuracy()) live.location.accuracy.roundToInt() else null
        val accText = if (accuracyM != null) " (accuracy lagbhag ${accuracyM}m)" else ""
        val addressText =
          if (live.fullAddress.isNotBlank()) {
            "Aapki live location: ${live.fullAddress}$accText. Coordinates: $latStr, $lonStr"
          } else {
            "Aapki live coordinates: $latStr, $lonStr$accText (address network se resolve nahi hua)."
          }
        ToolExecutionResult(addressText)
      }
    }
  }

  suspend fun openGoogleMaps(
    rawDestination: String,
    rawOrigin: String,
    rawMode: String,
    navigate: Boolean,
  ): ToolExecutionResult {
    val destination = rawDestination.trim()
    val origin = rawOrigin.trim()
    val modeKey = normalizeTravelMode(rawMode)
    val mapsInstalled = isGoogleMapsInstalled()

    // No destination requested -> show user's live location on map (or open Google Maps home).
    if (destination.isBlank() && origin.isBlank()) {
      val live = resolveLiveLocation()
      val uri =
        if (live is LiveLocationResult.Success) {
          val lat = String.format(Locale.US, "%.6f", live.location.latitude)
          val lon = String.format(Locale.US, "%.6f", live.location.longitude)
          Uri.parse("geo:$lat,$lon?q=$lat,$lon(${URLEncoder.encode("Mera Location", "UTF-8")})")
        } else {
          if (live is LiveLocationResult.PermissionMissing) {
            onRequestLocationPermission()
          }
          Uri.parse("https://maps.google.com")
        }
      return launchMapIntent(uri, mapsInstalled, "Google Maps khol diya")
    }

    val encDest = URLEncoder.encode(destination, "UTF-8")
    val useNavigationUri =
      navigate && origin.isBlank() && modeKey != "transit" && mapsInstalled

    val (uri, successMsg) =
      when {
        useNavigationUri -> {
          val navMode =
            when (modeKey) {
              "walking" -> "w"
              "bicycling" -> "b"
              "two_wheeler" -> "l"
              else -> "d"
            }
          Uri.parse("google.navigation:q=$encDest&mode=$navMode") to
            "Google Maps me '$destination' ke liye live navigation shuru kar di ($modeKey)"
        }
        origin.isNotBlank() -> {
          val encOrigin = URLEncoder.encode(origin, "UTF-8")
          Uri.parse(
            "https://www.google.com/maps/dir/?api=1&origin=$encOrigin&destination=$encDest&travelmode=$modeKey",
          ) to "Google Maps me '$origin' se '$destination' ka rasta khol diya ($modeKey)"
        }
        navigate -> {
          Uri.parse(
            "https://www.google.com/maps/dir/?api=1&destination=$encDest&travelmode=$modeKey",
          ) to "Google Maps me '$destination' ka rasta khol diya ($modeKey)"
        }
        else -> {
          if (mapsInstalled) {
            Uri.parse("geo:0,0?q=$encDest") to "Google Maps me '$destination' dikha raha hoon"
          } else {
            Uri.parse("https://www.google.com/maps/search/?api=1&query=$encDest") to
              "Maps me '$destination' search khol diya"
          }
        }
      }

    return launchMapIntent(uri, mapsInstalled, successMsg)
  }

  private fun launchMapIntent(
    uri: Uri,
    mapsInstalled: Boolean,
    successMsg: String,
  ): ToolExecutionResult {
    return try {
      val intent =
        Intent(Intent.ACTION_VIEW, uri).apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          if (mapsInstalled) setPackage(MAPS_PACKAGE)
        }
      if (intent.resolveActivity(context.packageManager) != null) {
        context.startActivity(intent)
        ToolExecutionResult(successMsg)
      } else {
        // Fallback without package restriction (opens browser or another maps app)
        val fallback = Intent(Intent.ACTION_VIEW, uri).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        context.startActivity(fallback)
        ToolExecutionResult(successMsg)
      }
    } catch (e: Exception) {
      AppLog.e(TAG, "Failed to launch Google Maps for $uri", e)
      ToolExecutionResult("Google Maps nahi khul saka: ${e.message ?: "error"}", isError = true)
    }
  }

  private fun isGoogleMapsInstalled(): Boolean {
    return try {
      context.packageManager.getPackageInfo(MAPS_PACKAGE, 0)
      true
    } catch (_: Exception) {
      false
    }
  }

  private fun normalizeTravelMode(raw: String): String {
    val clean = raw.trim().lowercase(Locale.ROOT)
    return when {
      clean.contains("walk") || clean.contains("paidal") || clean == "w" -> "walking"
      clean.contains("cycle") || clean.contains("bicycle") || clean == "b" -> "bicycling"
      clean.contains("bike") || clean.contains("scooter") || clean.contains("two") || clean == "l" ->
        "two_wheeler"
      clean.contains("transit") || clean.contains("bus") || clean.contains("train") ||
        clean.contains("metro") -> "transit"
      else -> "driving"
    }
  }

  private fun hasLocationPermission(): Boolean {
    val fine =
      ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    val coarse =
      ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    return fine || coarse
  }

  private sealed interface LiveLocationResult {
    data class Success(
      val location: Location,
      val fullAddress: String,
      val shortLabel: String,
    ) : LiveLocationResult

    data object PermissionMissing : LiveLocationResult

    data class Unavailable(val reason: String) : LiveLocationResult
  }

  @SuppressLint("MissingPermission")
  private suspend fun resolveLiveLocation(): LiveLocationResult {
    if (!hasLocationPermission()) {
      return LiveLocationResult.PermissionMissing
    }
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
      ?: return LiveLocationResult.Unavailable("Location service is phone par available nahi hai.")

    val gpsEnabled = safeIsProviderEnabled(lm, LocationManager.GPS_PROVIDER)
    val networkEnabled = safeIsProviderEnabled(lm, LocationManager.NETWORK_PROVIDER)
    val fusedEnabled =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        safeIsProviderEnabled(lm, LocationManager.FUSED_PROVIDER)
      } else {
        false
      }

    // Build ordered list of providers to try for a fresh fix.
    val providers = mutableListOf<String>()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && fusedEnabled) {
      providers.add(LocationManager.FUSED_PROVIDER)
    }
    if (gpsEnabled) providers.add(LocationManager.GPS_PROVIDER)
    if (networkEnabled) providers.add(LocationManager.NETWORK_PROVIDER)

    var bestLocation: Location? = null
    for (provider in providers) {
      val fresh = requestFreshLocation(lm, provider, timeoutMs = 4_500L)
      if (fresh != null) {
        bestLocation = fresh
        break
      }
    }

    // Fallback to freshest cached fix (last-known) if active fix timed out indoors.
    if (bestLocation == null) {
      bestLocation = getBestLastKnownLocation(lm)
    }

    if (bestLocation == null) {
      val msg =
        if (!gpsEnabled && !networkEnabled && !fusedEnabled) {
          "Phone me Location (GPS) band hai. Please phone ki Location ON karo aur dobara try karo."
        } else {
          "Live GPS signal abhi nahi mila. Khuli jagah me try karo ya Location settings check karo."
        }
      return LiveLocationResult.Unavailable(msg)
    }

    val address = reverseGeocode(bestLocation.latitude, bestLocation.longitude)
    val fullAddress = formatFullAddress(address)
    val shortLabel = formatShortLabel(address)
    return LiveLocationResult.Success(bestLocation, fullAddress, shortLabel)
  }

  private fun safeIsProviderEnabled(lm: LocationManager, provider: String): Boolean {
    return try {
      lm.isProviderEnabled(provider)
    } catch (_: Exception) {
      false
    }
  }

  @SuppressLint("MissingPermission")
  private suspend fun requestFreshLocation(
    lm: LocationManager,
    provider: String,
    timeoutMs: Long,
  ): Location? {
    return withTimeoutOrNull(timeoutMs) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        suspendCancellableCoroutine { cont ->
          val signal = CancellationSignal()
          cont.invokeOnCancellation { signal.cancel() }
          try {
            lm.getCurrentLocation(
              provider,
              signal,
              ContextCompat.getMainExecutor(context),
            ) { loc ->
              if (cont.isActive) cont.resume(loc)
            }
          } catch (e: Exception) {
            AppLog.e(TAG, "getCurrentLocation failed for $provider", e)
            if (cont.isActive) cont.resume(null)
          }
        }
      } else {
        suspendCancellableCoroutine { cont ->
          val listener =
            object : LocationListener {
              override fun onLocationChanged(location: Location) {
                try {
                  lm.removeUpdates(this)
                } catch (_: Exception) {
                }
                if (cont.isActive) cont.resume(location)
              }

              @Deprecated("Deprecated in Java")
              override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
              override fun onProviderEnabled(provider: String) {}
              override fun onProviderDisabled(provider: String) {}
            }
          cont.invokeOnCancellation {
            try {
              lm.removeUpdates(listener)
            } catch (_: Exception) {
            }
          }
          try {
            @Suppress("DEPRECATION")
            lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
          } catch (e: Exception) {
            AppLog.e(TAG, "requestSingleUpdate failed for $provider", e)
            if (cont.isActive) cont.resume(null)
          }
        }
      }
    }
  }

  @SuppressLint("MissingPermission")
  private fun getBestLastKnownLocation(lm: LocationManager): Location? {
    val candidates = mutableListOf<String>()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      candidates.add(LocationManager.FUSED_PROVIDER)
    }
    candidates.add(LocationManager.GPS_PROVIDER)
    candidates.add(LocationManager.NETWORK_PROVIDER)
    candidates.add(LocationManager.PASSIVE_PROVIDER)

    var best: Location? = null
    for (p in candidates) {
      val loc =
        try {
          lm.getLastKnownLocation(p)
        } catch (_: Exception) {
          null
        } ?: continue
      if (best == null || loc.time > best.time) {
        best = loc
      }
    }
    return best
  }

  private suspend fun reverseGeocode(lat: Double, lon: Double): Address? {
    if (!Geocoder.isPresent()) return null
    val geocoder = Geocoder(context, Locale.ENGLISH)
    return withTimeoutOrNull(5_000L) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        suspendCancellableCoroutine { cont ->
          try {
            geocoder.getFromLocation(
              lat,
              lon,
              1,
              object : Geocoder.GeocodeListener {
                override fun onGeocode(addresses: MutableList<Address>) {
                  if (cont.isActive) cont.resume(addresses.firstOrNull())
                }

                override fun onError(errorMessage: String?) {
                  if (cont.isActive) cont.resume(null)
                }
              },
            )
          } catch (_: Exception) {
            if (cont.isActive) cont.resume(null)
          }
        }
      } else {
        withContext(Dispatchers.IO) {
          try {
            @Suppress("DEPRECATION")
            geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()
          } catch (_: Exception) {
            null
          }
        }
      }
    }
  }

  private fun formatFullAddress(addr: Address?): String {
    if (addr == null) return ""
    val line = addr.getAddressLine(0)?.trim().orEmpty()
    if (line.isNotEmpty()) return line
    return listOfNotNull(
      addr.subLocality,
      addr.locality,
      addr.subAdminArea,
      addr.adminArea,
      addr.postalCode,
      addr.countryName,
    ).map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ")
  }

  private fun formatShortLabel(addr: Address?): String {
    if (addr == null) return ""
    return listOfNotNull(
      addr.locality ?: addr.subAdminArea,
      addr.adminArea,
      addr.countryName,
    ).map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ")
  }

  private data class GeoTarget(
    val label: String,
    val latitude: Double,
    val longitude: Double,
  )

  private fun geocodePlace(rawQuery: String): GeoTarget? {
    val candidates = mutableListOf(rawQuery.trim())
    if (rawQuery.contains(",")) {
      val firstPart = rawQuery.substringBefore(",").trim()
      if (firstPart.isNotEmpty() && firstPart != rawQuery.trim()) {
        candidates.add(firstPart)
      }
    }

    for (q in candidates) {
      for (lang in listOf("en", "hi")) {
        val target = queryOpenMeteoGeocoding(q, lang)
        if (target != null) return target
      }
    }
    return null
  }

  private fun queryOpenMeteoGeocoding(query: String, lang: String): GeoTarget? {
    val encoded = URLEncoder.encode(query, "UTF-8")
    val url =
      "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=5&language=$lang&format=json"
    val request =
      Request.Builder()
        .url(url)
        .header("User-Agent", "JarvisWeather/1.0")
        .get()
        .build()

    return try {
      httpClient.newCall(request).execute().use { response ->
        if (!response.isSuccessful) return null
        val body = response.body?.string().orEmpty()
        if (body.isBlank()) return null
        val root = JSONObject(body)
        val results = root.optJSONArray("results") ?: return null
        if (results.length() == 0) return null
        val best = results.getJSONObject(0)
        val labelParts =
          listOf(
            best.optString("name"),
            best.optString("admin1"),
            best.optString("country"),
          ).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        GeoTarget(
          label = labelParts.joinToString(", ").ifBlank { query },
          latitude = best.getDouble("latitude"),
          longitude = best.getDouble("longitude"),
        )
      }
    } catch (e: Exception) {
      AppLog.e(TAG, "Geocoding failed for '$query' ($lang)", e)
      null
    }
  }

  private fun fetchForecastJson(lat: Double, lon: Double): JSONObject {
    val latStr = String.format(Locale.US, "%.4f", lat)
    val lonStr = String.format(Locale.US, "%.4f", lon)
    val url =
      "https://api.open-meteo.com/v1/forecast" +
        "?latitude=$latStr&longitude=$lonStr" +
        "&current=temperature_2m,relative_humidity_2m,apparent_temperature,precipitation,rain,showers,weather_code,wind_speed_10m,cloud_cover" +
        "&hourly=precipitation_probability,weather_code,temperature_2m" +
        "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_probability_max" +
        "&timezone=auto&forecast_days=3"
    val request =
      Request.Builder()
        .url(url)
        .header("User-Agent", "JarvisWeather/1.0")
        .get()
        .build()

    httpClient.newCall(request).execute().use { response ->
      if (!response.isSuccessful) {
        throw IllegalStateException("HTTP ${response.code}")
      }
      val body = response.body?.string().orEmpty()
      if (body.isBlank()) throw IllegalStateException("Empty weather response")
      return JSONObject(body)
    }
  }

  companion object {
    private const val TAG = "WeatherAndLocation"
    private const val MAPS_PACKAGE = "com.google.android.apps.maps"

    internal fun formatWeatherReport(placeLabel: String, root: JSONObject): String {
      val current = root.optJSONObject("current") ?: return "Mausam data nahi mila ($placeLabel)."
      val tzAbbr = root.optString("timezone_abbreviation", "")
      val currentTime = current.optString("time", "")
      val tempC = current.optDouble("temperature_2m", Double.NaN)
      val feelsC = current.optDouble("apparent_temperature", Double.NaN)
      val humidity = current.optInt("relative_humidity_2m", -1)
      val windKmh = current.optDouble("wind_speed_10m", Double.NaN)
      val clouds = current.optInt("cloud_cover", -1)
      val precipMm = current.optDouble("precipitation", 0.0)
      val wmoCode = current.optInt("weather_code", -1)

      val sb = StringBuilder()
      sb.append("Live Mausam - ").append(placeLabel)
      if (currentTime.isNotBlank()) {
        sb.append(" (").append(currentTime.replace('T', ' '))
        if (tzAbbr.isNotBlank()) sb.append(" ").append(tzAbbr)
        sb.append(")")
      }
      sb.append(":\n")

      sb.append("Abhi: ")
      if (!tempC.isNaN()) sb.append(String.format(Locale.US, "%.1f°C", tempC))
      if (!feelsC.isNaN()) sb.append(" (feels like ").append(String.format(Locale.US, "%.1f°C", feelsC)).append(")")
      sb.append(", ").append(describeWmoCode(wmoCode))
      sb.append(".\n")

      val details = mutableListOf<String>()
      if (precipMm > 0.0) {
        details.add("abhi baarish ${String.format(Locale.US, "%.1f", precipMm)}mm")
      } else {
        details.add("abhi baarish nahi ho rahi")
      }
      if (humidity >= 0) details.add("nami $humidity%")
      if (clouds >= 0) details.add("baadal $clouds%")
      if (!windKmh.isNaN()) details.add("hawa ${String.format(Locale.US, "%.0f", windKmh)} km/h")
      sb.append(details.joinToString(", ")).append(".\n")

      // Next 6 and 12 hours rain chance
      val hourly = root.optJSONObject("hourly")
      if (hourly != null && currentTime.length >= 13) {
        val hTimes = hourly.optJSONArray("time")
        val hProb = hourly.optJSONArray("precipitation_probability")
        if (hTimes != null && hProb != null) {
          val targetPrefix = currentTime.take(13)
          var startIdx = -1
          for (i in 0 until hTimes.length()) {
            if (hTimes.optString(i).startsWith(targetPrefix)) {
              startIdx = i
              break
            }
          }
          if (startIdx >= 0) {
            val end6 = minOf(startIdx + 6, hProb.length())
            val end12 = minOf(startIdx + 12, hProb.length())
            var max6 = 0
            var max12 = 0
            for (i in startIdx until end6) {
              if (!hProb.isNull(i)) max6 = maxOf(max6, hProb.optInt(i, 0))
            }
            for (i in startIdx until end12) {
              if (!hProb.isNull(i)) max12 = maxOf(max12, hProb.optInt(i, 0))
            }
            sb.append("Agle 6 ghante baarish chance: $max6% | Agle 12 ghante max: $max12%.\n")
          }
        }
      }

      // Daily 3-day outlook
      val daily = root.optJSONObject("daily")
      if (daily != null) {
        val dDates = daily.optJSONArray("time")
        val dCodes = daily.optJSONArray("weather_code")
        val dMax = daily.optJSONArray("temperature_2m_max")
        val dMin = daily.optJSONArray("temperature_2m_min")
        val dProb = daily.optJSONArray("precipitation_probability_max")
        val dRain = daily.optJSONArray("precipitation_sum")
        if (dDates != null) {
          val dayNames = listOf("Aaj", "Kal", "Parson")
          for (i in 0 until minOf(dDates.length(), 3)) {
            val label = dayNames.getOrElse(i) { dDates.optString(i) }
            val maxT = if (dMax != null && !dMax.isNull(i)) String.format(Locale.US, "%.0f°C", dMax.optDouble(i)) else "-"
            val minT = if (dMin != null && !dMin.isNull(i)) String.format(Locale.US, "%.0f°C", dMin.optDouble(i)) else "-"
            val codeDesc = if (dCodes != null && !dCodes.isNull(i)) describeWmoCode(dCodes.optInt(i, -1)) else ""
            val prob = if (dProb != null && !dProb.isNull(i)) dProb.optInt(i, 0) else 0
            val rain = if (dRain != null && !dRain.isNull(i)) dRain.optDouble(i, 0.0) else 0.0
            sb.append("$label (${dDates.optString(i)}): $minT–$maxT, $codeDesc, baarish chance $prob%")
            if (rain > 0.0) sb.append(" (${String.format(Locale.US, "%.1f", rain)}mm)")
            sb.append("\n")
          }
        }
      }

      return sb.toString().trim()
    }

    private fun describeWmoCode(code: Int): String =
      when (code) {
        0 -> "saaf aasmaan"
        1 -> "zyadatar saaf"
        2 -> "halke baadal"
        3 -> "ghane baadal"
        45, 48 -> "kohra (fog)"
        51, 53, 55 -> "halki boondabandi"
        56, 57 -> "thandi boondabandi"
        61 -> "halki baarish"
        63 -> "medium baarish"
        65 -> "tez baarish"
        66, 67 -> "jamne wali baarish"
        71, 73, 75, 77 -> "barfbari (snow)"
        80 -> "halki bauchar"
        81 -> "medium bauchar"
        82 -> "bhaari bauchar"
        85, 86 -> "barf ki bauchar"
        95 -> "aandhi-toofan aur garaj ke saath baarish"
        96, 99 -> "bhaari toofan aur ole padne ka khatra"
        else -> "saamaanya mausam"
      }
  }
}
