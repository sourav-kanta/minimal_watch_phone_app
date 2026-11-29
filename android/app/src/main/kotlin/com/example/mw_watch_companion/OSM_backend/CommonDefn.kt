package com.example.mw_watch_companion.OSM_backend

import android.util.Log

const val ROUTE_HIGHWAY_CODE = 0
const val MAX_RENDER_HIGHWAY_CODE = 6

fun highwayCode(type: String): Int = when (type) {
    "navigation_route" -> 0
    "motorway", "motorway_link" -> 1
    "trunk", "trunk_link" -> 2
    "primary", "primary_link" -> 3
    "secondary", "secondary_link" -> 4
    "tertiary", "tertiary_link" -> 5
    "residential", "living_street" -> 6
    "unclassified", "road" -> 7
    "service" -> 8
    "pedestrian", "footway", "path", "cycleway",
    "steps", "track", "bridleway" -> 9
    else -> 10
}

data class GeoPoint(
    val latitude: Double,
    val longitude: Double
)

data class GeoBounds(
    val north: Double,
    val south: Double,
    val east: Double,
    val west: Double
)

data class RoadWay(
    val id: Long,
    val highwayType: String,
    val vertices: List<GeoPoint>
)

data class MapCache(
    val center: GeoPoint,
    val bounds: GeoBounds,
    val boundaryVertices: List<GeoPoint>,
    val roads: List<RoadWay>
)

data class ViewPoint(
    val x: Int,
    val y: Int
)

data class ViewPolyline(
    val highwayCode: Int,
    val points: List<ViewPoint>
)

data class View(
    val width: Int,
    val height: Int,
    val polylines: List<ViewPolyline>
)

fun View.printView(tag: String = "Viewport") {
    Log.d(tag, "View: ${width}x${height}, polylines=${polylines.size}")

    polylines.forEachIndexed { index, poly ->
        val pts = poly.points.joinToString(" -> ") { "(${it.x},${it.y})" }
        Log.d(tag, "[$index] code=${poly.highwayCode} (${poly.points.size} pts): $pts")
    }
}