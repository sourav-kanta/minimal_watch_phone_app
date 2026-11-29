package com.example.mw_watch_companion.OSM_backend

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

// TODO: Handle bearing wraparound and 180-degree heading jumps.
// Normalize bearing changes to the shortest angular difference and
// consider smoothing heading transitions to avoid sudden map rotations
class ViewportRenderer(
    private val zoomLevel: Int = 16,
    private val viewportWidth: Int = 128,
    private val viewportHeight: Int = 160,
    private val maxHighwayCode: Int = MAX_RENDER_HIGHWAY_CODE,
    private val perpTolerancePx: Double = 1.5,
    private val maxAngleDegrees: Double = 20.0,
    private val minRemnantPx: Double = 1.5,
    private val minInteriorCutPx: Double = 2.5
) {
    companion object {
        private const val EARTH_RADIUS = 6378137.0
        private const val MAX_LATITUDE = 85.0511287798066
    }

    private val metersPerPixel =
        (2.0 * PI * EARTH_RADIUS) /
            (256.0 * (1 shl zoomLevel))

    private val centerX = (viewportWidth - 1) / 2.0
    private val centerY = (viewportHeight - 1) / 2.0
    private val perpToleranceSq = perpTolerancePx * perpTolerancePx
    private val cosMaxAngle = cos(maxAngleDegrees * PI / 180.0)

    private class SegmentGeometry(
        start: ViewPoint,
        end: ViewPoint
    ) {
        val x0: Double = start.x.toDouble()
        val y0: Double = start.y.toDouble()
        val x1: Double = end.x.toDouble()
        val y1: Double = end.y.toDouble()
        val dx: Double = x1 - x0
        val dy: Double = y1 - y0
        val lengthSq: Double = dx * dx + dy * dy
        val length: Double = sqrt(lengthSq)
        val ux: Double = dx / length
        val uy: Double = dy / length
        val minX: Double = min(x0, x1)
        val maxX: Double = max(x0, x1)
        val minY: Double = min(y0, y1)
        val maxY: Double = max(y0, y1)
    }

    init {
        require(zoomLevel in 0..22)
        require(viewportWidth > 0 && viewportHeight > 0)
        require(maxHighwayCode >= ROUTE_HIGHWAY_CODE)
    }

    private fun projectX(longitude: Double): Double =
        EARTH_RADIUS * longitude * PI / 180.0

    private fun projectY(latitude: Double): Double {
        val radians =
            latitude.coerceIn(-MAX_LATITUDE, MAX_LATITUDE) * PI / 180.0
        return EARTH_RADIUS * ln(tan(PI / 4.0 + radians / 2.0))
    }

    fun render(
        cache: MapCache?,
        route: List<RoadWay>?,
        latitude: Double,
        longitude: Double,
        bearingDegrees: Float
    ): View {
        require(latitude.isFinite() && latitude in -90.0..90.0)
        require(longitude.isFinite() && longitude in -180.0..180.0)
        require(bearingDegrees.isFinite())

        val originX = projectX(longitude)
        val originY = projectY(latitude)

        val bearing = Math.toRadians(
            ((bearingDegrees.toDouble() % 360.0) + 360.0) % 360.0
        )
        val cosBearing = cos(bearing)
        val sinBearing = sin(bearing)

        val buckets = Array(maxHighwayCode + 1) { ArrayList<RoadWay>() }
        route?.forEach { road ->
            val code = highwayCode(road.highwayType)
            if (code in ROUTE_HIGHWAY_CODE..maxHighwayCode) {
                buckets[code].add(road)
            }
        }
        cache?.roads?.forEach { road ->
            val code = highwayCode(road.highwayType)
            if (code in ROUTE_HIGHWAY_CODE..maxHighwayCode) {
                buckets[code].add(road)
            }
        }

        val polylines = ArrayList<ViewPolyline>()
        val seenEdges = HashSet<Long>()
        val routeSegments = ArrayList<SegmentGeometry>()
        val covered = ArrayList<Pair<Double, Double>>(8)

        for (code in ROUTE_HIGHWAY_CODE..maxHighwayCode) {
            val isRoute = (code == ROUTE_HIGHWAY_CODE)

            for (road in buckets[code]) {
                var prevX = 0.0
                var prevY = 0.0
                var hasPrev = false
                var chain = ArrayList<ViewPoint>()

                fun flushChain() {
                    if (chain.size >= 2) {
                        polylines.add(ViewPolyline(code, chain))
                        chain = ArrayList()
                    } else if (chain.isNotEmpty()) {
                        chain.clear()
                    }
                }

                fun appendSegment(a: ViewPoint, b: ViewPoint) {
                    if (chain.isEmpty()) {
                        chain.add(a)
                        chain.add(b)
                    } else if (chain.last() == a) {
                        chain.add(b)
                    } else {
                        flushChain()
                        chain.add(a)
                        chain.add(b)
                    }
                }

                for (point in road.vertices) {
                    val east = (projectX(point.longitude) - originX) / metersPerPixel
                    val north = (projectY(point.latitude) - originY) / metersPerPixel

                    val currX = centerX + east * cosBearing - north * sinBearing
                    val currY = centerY - east * sinBearing - north * cosBearing

                    if (hasPrev) {
                        val clipped = clipSegment(prevX, prevY, currX, currY)
                        if (clipped == null) {
                            flushChain()
                        } else {
                            val p1 = ViewPoint(
                                clipped[0].roundToInt(),
                                clipped[1].roundToInt()
                            )
                            val p2 = ViewPoint(
                                clipped[2].roundToInt(),
                                clipped[3].roundToInt()
                            )

                            if (p1 != p2) {
                                val edgeKey = undirectedEdgeKey(p1, p2)
                                if (isRoute) {
                                    if (!seenEdges.add(edgeKey)) {
                                        flushChain()
                                    } else {
                                        routeSegments.add(SegmentGeometry(p1, p2))
                                        appendSegment(p1, p2)
                                    }
                                } else if (seenEdges.contains(edgeKey)) {
                                    flushChain()
                                } else if (routeSegments.isEmpty()) {
                                    seenEdges.add(edgeKey)
                                    appendSegment(p1, p2)
                                } else {
                                    processRoadSegmentAgainstRoute(
                                        p1 = p1,
                                        p2 = p2,
                                        edgeKey = edgeKey,
                                        routes = routeSegments,
                                        covered = covered,
                                        seenEdges = seenEdges,
                                        appendSegment = ::appendSegment,
                                        flushChain = ::flushChain
                                    )
                                }
                            }
                        }
                    }

                    prevX = currX
                    prevY = currY
                    hasPrev = true
                }

                flushChain()
            }
        }

        return View(
            width = viewportWidth,
            height = viewportHeight,
            polylines = polylines
        )
    }

    private fun processRoadSegmentAgainstRoute(
        p1: ViewPoint,
        p2: ViewPoint,
        edgeKey: Long,
        routes: List<SegmentGeometry>,
        covered: MutableList<Pair<Double, Double>>,
        seenEdges: MutableSet<Long>,
        appendSegment: (ViewPoint, ViewPoint) -> Unit,
        flushChain: () -> Unit
    ) {
        val road = SegmentGeometry(p1, p2)
        covered.clear()

        for (route in routes) {
            if (road.maxX + perpTolerancePx < route.minX ||
                route.maxX + perpTolerancePx < road.minX ||
                road.maxY + perpTolerancePx < route.minY ||
                route.maxY + perpTolerancePx < road.minY
            ) continue

            if (pointToSegmentDistSq(road.x0, road.y0, route) <= perpToleranceSq &&
                pointToSegmentDistSq(road.x1, road.y1, route) <= perpToleranceSq
            ) {
                flushChain()
                return
            }

            val cosAngle = abs(road.ux * route.ux + road.uy * route.uy)
            if (cosAngle < cosMaxAngle) {
                if (pointToSegmentDistSq(route.x0, route.y0, road) <= perpToleranceSq &&
                    pointToSegmentDistSq(route.x1, route.y1, road) <= perpToleranceSq
                ) {
                    val t0 = projectParam(route.x0, route.y0, road)
                    val t1 = projectParam(route.x1, route.y1, road)
                    val lo = min(t0, t1)
                    val hi = max(t0, t1)
                    if (hi - lo > 1e-6) {
                        covered.add(lo to hi)
                    }
                }
                continue
            }

            val d0 = (road.x0 - route.x0) * (-route.uy) + (road.y0 - route.y0) * route.ux
            val d1 = (road.x1 - route.x0) * (-route.uy) + (road.y1 - route.y0) * route.ux
            val perpInterval = solveLinearInterval(d0, d1, -perpTolerancePx, perpTolerancePx)
                ?: continue

            val s0 = (road.x0 - route.x0) * route.ux + (road.y0 - route.y0) * route.uy
            val s1 = (road.x1 - route.x0) * route.ux + (road.y1 - route.y0) * route.uy
            val longInterval = solveLinearInterval(s0, s1, 0.0, route.length)
                ?: continue

            val tStart = max(perpInterval.first, longInterval.first)
            val tEnd = min(perpInterval.second, longInterval.second)
            if (tEnd - tStart > 1e-6) {
                covered.add(tStart to tEnd)
            }
        }

        if (covered.isEmpty()) {
            seenEdges.add(edgeKey)
            appendSegment(p1, p2)
            return
        }

        var emitted = false
        emitUncoveredRemnants(road, covered) { ra, rb ->
            if (seenEdges.add(undirectedEdgeKey(ra, rb))) {
                appendSegment(ra, rb)
                emitted = true
            } else {
                flushChain()
            }
        }
        if (!emitted) {
            flushChain()
        }
    }

    private fun emitUncoveredRemnants(
        road: SegmentGeometry,
        covered: MutableList<Pair<Double, Double>>,
        emit: (ViewPoint, ViewPoint) -> Unit
    ) {
        covered.sortBy { it.first }

        val mergeGapT = minRemnantPx / road.length
        val merged = ArrayList<Pair<Double, Double>>(covered.size)
        var curStart = covered[0].first
        var curEnd = covered[0].second

        for (i in 1 until covered.size) {
            val (nextStart, nextEnd) = covered[i]
            if (nextStart <= curEnd + mergeGapT) {
                curEnd = max(curEnd, nextEnd)
            } else {
                merged.add(curStart to curEnd)
                curStart = nextStart
                curEnd = nextEnd
            }
        }
        merged.add(curStart to curEnd)

        var cursor = 0.0
        for ((start, end) in merged) {
            val touchesBoundary = start <= mergeGapT || end >= 1.0 - mergeGapT
            val cutLengthPx = (end - start) * road.length
            if (!touchesBoundary && cutLengthPx < minInteriorCutPx) {
                continue
            }

            if (start > cursor && (start - cursor) * road.length >= minRemnantPx) {
                addSubSegment(road, cursor, start, emit)
            }
            if (end > cursor) {
                cursor = end
            }
        }

        if (1.0 > cursor && (1.0 - cursor) * road.length >= minRemnantPx) {
            addSubSegment(road, cursor, 1.0, emit)
        }
    }

    private fun addSubSegment(
        road: SegmentGeometry,
        tStart: Double,
        tEnd: Double,
        emit: (ViewPoint, ViewPoint) -> Unit
    ) {
        val sx = (road.x0 + tStart * road.dx).roundToInt()
        val sy = (road.y0 + tStart * road.dy).roundToInt()
        val ex = (road.x0 + tEnd * road.dx).roundToInt()
        val ey = (road.y0 + tEnd * road.dy).roundToInt()

        if (sx != ex || sy != ey) {
            emit(ViewPoint(sx, sy), ViewPoint(ex, ey))
        }
    }

    private fun projectParam(px: Double, py: Double, seg: SegmentGeometry): Double =
        (((px - seg.x0) * seg.dx + (py - seg.y0) * seg.dy) / seg.lengthSq).coerceIn(0.0, 1.0)

    private fun pointToSegmentDistSq(px: Double, py: Double, seg: SegmentGeometry): Double {
        val t = projectParam(px, py, seg)
        val projX = seg.x0 + t * seg.dx
        val projY = seg.y0 + t * seg.dy
        val ex = px - projX
        val ey = py - projY
        return ex * ex + ey * ey
    }

    private fun solveLinearInterval(
        v0: Double,
        v1: Double,
        minVal: Double,
        maxVal: Double
    ): Pair<Double, Double>? {
        val dv = v1 - v0
        if (abs(dv) < 1e-12) {
            return if (v0 in minVal..maxVal) 0.0 to 1.0 else null
        }

        val t1 = (minVal - v0) / dv
        val t2 = (maxVal - v0) / dv
        val lo = min(t1, t2).coerceAtLeast(0.0)
        val hi = max(t1, t2).coerceAtMost(1.0)
        return if (hi - lo > 1e-6) lo to hi else null
    }

    private fun undirectedEdgeKey(a: ViewPoint, b: ViewPoint): Long {
        val pa = ((a.x.toLong() and 0xFFFF) shl 16) or (a.y.toLong() and 0xFFFF)
        val pb = ((b.x.toLong() and 0xFFFF) shl 16) or (b.y.toLong() and 0xFFFF)
        return if (pa <= pb) {
            (pa shl 32) or pb
        } else {
            (pb shl 32) or pa
        }
    }

    private fun clipSegment(
        x0: Double,
        y0: Double,
        x1: Double,
        y1: Double
    ): DoubleArray? {
        var ax = x0
        var ay = y0
        var bx = x1
        var by = y1

        fun outCode(x: Double, y: Double): Int {
            var code = 0
            if (x < 0.0) code = code or 1
            if (x > viewportWidth - 1.0) code = code or 2
            if (y < 0.0) code = code or 4
            if (y > viewportHeight - 1.0) code = code or 8
            return code
        }

        var codeA = outCode(ax, ay)
        var codeB = outCode(bx, by)

        while (true) {
            if ((codeA or codeB) == 0) {
                return doubleArrayOf(ax, ay, bx, by)
            }

            if ((codeA and codeB) != 0) return null

            val code = if (codeA != 0) codeA else codeB
            val dx = bx - ax
            val dy = by - ay

            val x: Double
            val y: Double

            when {
                (code and 8) != 0 -> {
                    if (abs(dy) < 1e-12) return null
                    x = ax + dx * ((viewportHeight - 1.0 - ay) / dy)
                    y = viewportHeight - 1.0
                }

                (code and 4) != 0 -> {
                    if (abs(dy) < 1e-12) return null
                    x = ax + dx * ((0.0 - ay) / dy)
                    y = 0.0
                }

                (code and 2) != 0 -> {
                    if (abs(dx) < 1e-12) return null
                    x = viewportWidth - 1.0
                    y = ay + dy * ((x - ax) / dx)
                }

                else -> {
                    if (abs(dx) < 1e-12) return null
                    x = 0.0
                    y = ay + dy * ((x - ax) / dx)
                }
            }

            if (code == codeA) {
                ax = x
                ay = y
                codeA = outCode(ax, ay)
            } else {
                bx = x
                by = y
                codeB = outCode(bx, by)
            }
        }
    }
}