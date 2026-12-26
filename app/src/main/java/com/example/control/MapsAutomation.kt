package com.example.control

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Official Android geo-intent and navigation launcher for Google Maps.
 * Never fabricates user location; lets Google Maps resolve "near me" using device location permissions.
 */
object MapsAutomation {

    private const val MAPS_PACKAGE = "com.google.android.apps.maps"

    fun openSearch(context: Context, query: String): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return false
        val encoded = Uri.encode(trimmed)
        val geoIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded")).apply {
            setPackage(MAPS_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val genericGeoIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val webFallback = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/maps/search/?api=1&query=$encoded"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(geoIntent); true }
            .getOrElse {
                runCatching { context.startActivity(genericGeoIntent); true }
                    .getOrElse {
                        runCatching { context.startActivity(webFallback); true }.getOrDefault(false)
                    }
            }
    }

    fun startNavigation(context: Context, destination: String): Boolean {
        val trimmed = destination.trim()
        if (trimmed.isEmpty()) return false
        val encoded = Uri.encode(trimmed)
        val navIntent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$encoded")).apply {
            setPackage(MAPS_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val webFallback = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$encoded"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(navIntent); true }
            .getOrElse {
                runCatching { context.startActivity(webFallback); true }.getOrDefault(false)
            }
    }
}
