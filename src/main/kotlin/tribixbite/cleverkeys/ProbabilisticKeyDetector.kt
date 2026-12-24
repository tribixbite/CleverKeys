package tribixbite.cleverkeys

import android.graphics.PointF
import tribixbite.cleverkeys.swipe.KeyLetter
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Probabilistic key detection using Gaussian weighting based on distance from swipe path.
 *
 * Its keys feed the ML capture, the one-key swipe of a continuous phrase, and a password field's
 * first letter; both swipe engines decode the raw path themselves.
 *
 * @param keyboardWidth width of the key area in px, without margins
 * @param keyboardHeight height of the key area in px, without margins
 * @param marginLeft x of the first key column, px (touch points are in view coordinates)
 * @param marginTop y of the first key row, px
 */
class ProbabilisticKeyDetector(
    private val keyboard: KeyboardData?,
    private val keyboardWidth: Float,
    private val keyboardHeight: Float,
    private val marginLeft: Float = 0f,
    private val marginTop: Float = 0f,
) {
    /**
     * Detect keys along a swipe path using probabilistic weighting
     */
    fun detectKeys(swipePath: List<PointF>?): List<KeyboardData.Key> {
        if (swipePath.isNullOrEmpty() || keyboard == null) {
            return emptyList()
        }

        // Calculate scale factors (pixels per unit)
        val scaleX = keyboardWidth / keyboard.keysWidth
        val scaleY = keyboardHeight / keyboard.keysHeight

        // Calculate probability map for all keys
        val keyProbabilities = mutableMapOf<KeyboardData.Key, Float>()

        // Process each point in the swipe path
        for (point in swipePath) {
            processPathPoint(point, keyProbabilities, scaleX, scaleY)
        }

        // Convert probabilities to ordered key sequence
        return extractKeySequence(keyProbabilities, swipePath)
    }

    /**
     * Process a single point on the swipe path
     */
    private fun processPathPoint(
        point: PointF, 
        keyProbabilities: MutableMap<KeyboardData.Key, Float>,
        scaleX: Float,
        scaleY: Float
    ) {
        // Find keys near this point
        val nearbyKeys = findNearbyKeys(point, scaleX, scaleY)

        // Calculate probability for each nearby key
        for (kwd in nearbyKeys) {
            val probability = calculateGaussianProbability(kwd.distance, kwd.key, scaleX)

            if (probability > MIN_PROBABILITY) {
                // Accumulate probability
                val currentProb = keyProbabilities[kwd.key] ?: 0f // getOrDefault is API 24
                keyProbabilities[kwd.key] = currentProb + probability
            }
        }
    }

    /**
     * Find keys within reasonable distance of a point
     */
    private fun findNearbyKeys(point: PointF, scaleX: Float, scaleY: Float): List<KeyWithDistance> {
        val nearbyKeys = mutableListOf<KeyWithDistance>()

        if (keyboard?.rows == null) {
            return nearbyKeys
        }

        // Check all keys (could be optimized with spatial indexing)
        forEachKeyCell(keyboard, scaleX, scaleY) { key, left, top, right, bottom ->
            if (isAlphabeticKey(key)) {
                // Distance from the point to the key's centre
                val dx = point.x - (left + right) / 2
                val dy = point.y - (top + bottom) / 2
                val distance = sqrt(dx * dx + dy * dy)

                // Only consider keys within 2x key width
                if (distance < max(right - left, bottom - top) * 2) {
                    nearbyKeys.add(KeyWithDistance(key, distance))
                }
            }
        }

        return nearbyKeys
    }

    /**
     * Every key with its rectangle in view coordinates, by the same rule as
     * [tribixbite.cleverkeys.a11y.KeyboardGeometry.computeKeyRects]: the top margin, a row's gap
     * above it (`row.shift`) and a key's gap before it (`key.shift`) all move the key. Without
     * them every key below a gap was looked for one offset too high (audit M-15).
     */
    private inline fun forEachKeyCell(
        keyboard: KeyboardData,
        scaleX: Float,
        scaleY: Float,
        action: (key: KeyboardData.Key, left: Float, top: Float, right: Float, bottom: Float) -> Unit,
    ) {
        var y = marginTop
        for (row in keyboard.rows) {
            val top = y + row.shift * scaleY
            val bottom = top + row.height * scaleY
            var x = marginLeft
            for (key in row.keys) {
                val left = x + key.shift * scaleX
                val right = left + key.width * scaleX
                action(key, left, top, right, bottom)
                x = right
            }
            y = bottom
        }
    }

    /**
     * Calculate Gaussian probability based on distance
     */
    private fun calculateGaussianProbability(distance: Float, key: KeyboardData.Key, scaleX: Float): Float {
        // Estimate key size
        val keySize = scaleX // Use unit width as base size
        val sigma = keySize * SIGMA_FACTOR

        // Gaussian formula: exp(-(distance^2) / (2 * sigma^2))
        return exp(-(distance * distance) / (2 * sigma * sigma))
    }

    /**
     * Find the key at a specific coordinate
     */
    fun getKeyAt(x: Float, y: Float): KeyboardData.Key? {
        if (keyboard?.rows == null) {
            return null
        }

        // Calculate scale factors (pixels per unit)
        val scaleX = keyboardWidth / keyboard.keysWidth
        val scaleY = keyboardHeight / keyboard.keysHeight

        forEachKeyCell(keyboard, scaleX, scaleY) { key, left, top, right, bottom ->
            if (x >= left && x < right && y >= top && y < bottom) return key
        }
        return null
    }

    /**
     * Extract ordered key sequence from probability map
     */
    private fun extractKeySequence(
        keyProbabilities: Map<KeyboardData.Key, Float>,
        swipePath: List<PointF>
    ): List<KeyboardData.Key> {
        // Filter keys by probability threshold
        val candidates = keyProbabilities.entries
            .map { (key, prob) ->
                val normalizedProb = prob / swipePath.size
                KeyCandidate(key, normalizedProb)
            }
            .filter { it.probability > PROBABILITY_THRESHOLD }
            .toMutableList()

        // Sort by probability
        candidates.sortByDescending { it.probability }

        // Order keys by their appearance along the path
        return orderKeysByPath(candidates, closestPointIndices(swipePath))
    }

    /**
     * Order keys based on when they appear along the swipe path
     */
    private fun orderKeysByPath(
        candidates: MutableList<KeyCandidate>,
        closestPoints: Map<KeyboardData.Key, Int>
    ): List<KeyboardData.Key> {
        // For each candidate, find its first strong appearance in the path
        for (candidate in candidates) {
            candidate.pathIndex = closestPoints[candidate.key] ?: -1
        }

        // Sort by path index
        candidates.sortBy { it.pathIndex }

        // Extract ordered keys
        return candidates
            .filter { it.pathIndex >= 0 }
            .map { it.key }
    }

    /**
     * Where along the path each key most strongly appears: the index of the point nearest its
     * centre, the first of equally near ones. It was the middle of the path for every key, so the
     * keys came out ordered by how long the finger stayed on them (audit M-15).
     */
    private fun closestPointIndices(swipePath: List<PointF>): Map<KeyboardData.Key, Int> {
        val board = keyboard ?: return emptyMap()
        val scaleX = keyboardWidth / board.keysWidth
        val scaleY = keyboardHeight / board.keysHeight
        val nearest = HashMap<KeyboardData.Key, Float>()
        val indices = HashMap<KeyboardData.Key, Int>()
        swipePath.forEachIndexed { index, point ->
            for (near in findNearbyKeys(point, scaleX, scaleY)) {
                val best = nearest[near.key]
                if (best == null || near.distance < best) {
                    nearest[near.key] = near.distance
                    indices[near.key] = index
                }
            }
        }
        return indices
    }

    /**
     * Check if key is alphabetic — the twin of ImprovedSwipeGestureRecognizer's gate.
     *
     * B-1 fix (2026-09-06 audit): was hard-coded a–z, which silently emptied every
     * probabilistic detection on non-Latin boards. Now delegates to the single
     * centre-letter definition ([KeyLetter.centreLetterOf]) shared with the recognizer
     * and the CTC routing gate, so the two gesture-layer gates cannot drift apart again.
     * Pinned by SwipeNonLatinSwipeTypingTest.
     */
    private fun isAlphabeticKey(key: KeyboardData.Key?): Boolean =
        KeyLetter.centreLetterOf(key?.keys?.getOrNull(0)) != null

    /**
     * Helper class for key with distance
     */
    private data class KeyWithDistance(
        val key: KeyboardData.Key,
        val distance: Float
    )

    /**
     * Helper class for key candidates
     */
    private data class KeyCandidate(
        val key: KeyboardData.Key,
        val probability: Float,
        var pathIndex: Int = -1
    )

    companion object {
        // Parameters for Gaussian probability
        private const val SIGMA_FACTOR = 0.5f // Key width/height multiplier for standard deviation
        private const val MIN_PROBABILITY = 0.01f // Minimum probability to consider a key
        private const val PROBABILITY_THRESHOLD = 0.3f // Minimum cumulative probability to register key

        /**
         * Apply Ramer-Douglas-Peucker algorithm for path simplification
         */
        @JvmStatic
        fun simplifyPath(points: List<PointF>?, epsilon: Float): List<PointF>? {
            if (points == null || points.size < 3) {
                return points
            }

            // Find point with maximum distance from line between first and last
            var maxDist = 0f
            var maxIndex = 0

            val first = points[0]
            val last = points[points.size - 1]

            for (i in 1 until points.size - 1) {
                val dist = perpendicularDistance(points[i], first, last)
                if (dist > maxDist) {
                    maxDist = dist
                    maxIndex = i
                }
            }

            // If max distance is greater than epsilon, recursively simplify
            return if (maxDist > epsilon) {
                // Recursive call
                val firstPart = simplifyPath(points.subList(0, maxIndex + 1), epsilon)
                val secondPart = simplifyPath(points.subList(maxIndex, points.size), epsilon)

                // Combine results
                val result = mutableListOf<PointF>()
                firstPart?.let { result.addAll(it.subList(0, it.size - 1)) }
                secondPart?.let { result.addAll(it) }
                result
            } else {
                // Return just the endpoints
                listOf(first, last)
            }
        }

        /**
         * Calculate perpendicular distance from point to line
         */
        @JvmStatic
        private fun perpendicularDistance(point: PointF, lineStart: PointF, lineEnd: PointF): Float {
            var dx = lineEnd.x - lineStart.x
            var dy = lineEnd.y - lineStart.y

            if (dx == 0f && dy == 0f) {
                // Line start and end are the same
                dx = point.x - lineStart.x
                dy = point.y - lineStart.y
                return sqrt(dx * dx + dy * dy)
            }

            var t = ((point.x - lineStart.x) * dx + (point.y - lineStart.y) * dy) / (dx * dx + dy * dy)
            t = max(0f, min(1f, t))

            val nearestX = lineStart.x + t * dx
            val nearestY = lineStart.y + t * dy

            dx = point.x - nearestX
            dy = point.y - nearestY

            return sqrt(dx * dx + dy * dy)
        }
    }
}
