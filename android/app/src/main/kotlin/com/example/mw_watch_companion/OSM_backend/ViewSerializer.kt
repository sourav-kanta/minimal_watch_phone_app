package com.example.mw_watch_companion.OSM_backend

class ViewSerializer {
    companion object {
        private const val FRAME_HEADER_SIZE = 2
        private const val POLY_HEADER_SIZE = 2
        private const val POINT_SIZE = 2
        private const val MAX_POINTS_PER_POLYLINE = 255
        private const val MAX_FRAME_BYTES = 1024
    }

    private data class EncodedPolyline(
        val code: Int,
        val points: List<ViewPoint>
    )

    fun serialize(view: View): UByteArray {
        require(view.width == 128 && view.height == 160)

        val grouped = Array(MAX_RENDER_HIGHWAY_CODE + 1) { ArrayList<List<ViewPoint>>() }

        for (poly in view.polylines) {
            val code = poly.highwayCode
            if (code !in ROUTE_HIGHWAY_CODE..MAX_RENDER_HIGHWAY_CODE) continue
            if (poly.points.size < 2) continue

            for (pt in poly.points) {
                require(pt.x in 0 until view.width && pt.y in 0 until view.height)
            }
            grouped[code].add(poly.points)
        }

        val selected = Array(MAX_RENDER_HIGHWAY_CODE + 1) { ArrayList<EncodedPolyline>() }
        var totalBytes = FRAME_HEADER_SIZE

        outer@ for (code in ROUTE_HIGHWAY_CODE..MAX_RENDER_HIGHWAY_CODE) {
            for (chain in grouped[code]) {
                var startIdx = 0
                while (startIdx < chain.size - 1) {
                    val maxPointsByBudget =
                        (MAX_FRAME_BYTES - totalBytes - POLY_HEADER_SIZE) / POINT_SIZE
                    if (maxPointsByBudget < 2) break@outer

                    val endIdx = minOf(
                        startIdx + MAX_POINTS_PER_POLYLINE,
                        startIdx + maxPointsByBudget,
                        chain.size
                    )
                    val chunk = chain.subList(startIdx, endIdx)
                    selected[code].add(EncodedPolyline(code, chunk))
                    totalBytes += POLY_HEADER_SIZE + chunk.size * POINT_SIZE

                    if (endIdx == chain.size) break
                    startIdx = endIdx - 1
                }
            }
        }

        val polylines = ArrayList<EncodedPolyline>()
        for (code in MAX_RENDER_HIGHWAY_CODE downTo ROUTE_HIGHWAY_CODE) {
            polylines.addAll(selected[code])
        }

        val polylineCount = polylines.size
        require(polylineCount <= 0xFFFF) { "Too many polylines: $polylineCount" }

        val output = UByteArray(totalBytes)
        var offset = 0
        output[offset++] = (polylineCount and 0xFF).toUByte()
        output[offset++] = ((polylineCount ushr 8) and 0xFF).toUByte()

        for (poly in polylines) {
            output[offset++] = poly.code.toUByte()
            output[offset++] = poly.points.size.toUByte()
            for (pt in poly.points) {
                output[offset++] = pt.x.toUByte()
                output[offset++] = pt.y.toUByte()
            }
        }

        return output
    }
}
