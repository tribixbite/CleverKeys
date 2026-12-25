package tribixbite.cleverkeys.customization

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.util.Log
import android.view.MotionEvent
import android.view.View
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.Defaults
import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.KeyboardData
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.SubLabelSizing
import tribixbite.cleverkeys.Theme
import tribixbite.cleverkeys.theme.ThemeProvider
import android.graphics.Typeface

/**
 * A magnified view of a single keyboard key showing all 8 short swipe directions.
 *
 * This view renders a zoomed (200%+) version of a key that:
 * - Shows the exact same styling as the real keyboard (theme, colors, fonts)
 * - Displays all currently mapped sub-labels in their correct positions (1-8)
 * - Provides 8 tappable direction zones for customization
 * - Shows visual indicators for mapped vs unmapped directions
 * - Mirrors the EXACT appearance from the actual keyboard
 *
 * The 8 directions correspond to sub-label indices in KeyboardData.Key.keys[]:
 * - 1 = NW (top-left)
 * - 2 = NE (top-right)
 * - 3 = SW (bottom-left)
 * - 4 = SE (bottom-right)
 * - 5 = W (center-left)
 * - 6 = E (center-right)
 * - 7 = N (top-center)
 * - 8 = S (bottom-center)
 */
class KeyMagnifierView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    companion object {
        private const val TAG = "KeyMagnifierView"

        /** Scale factor for magnification (200% = 2.0) */
        const val MAGNIFICATION_SCALE = 2.0f

        /** Sublabel base size as a fraction of the magnified key's height. */
        private const val SUB_LABEL_HEIGHT_FRACTION = 0.14f

        /** Direction index to position mapping - matches Keyboard2View layout */
        val DIRECTION_POSITIONS = mapOf(
            1 to SwipeDirection.NW,   // Top-left
            2 to SwipeDirection.NE,   // Top-right
            3 to SwipeDirection.SW,   // Bottom-left
            4 to SwipeDirection.SE,   // Bottom-right
            5 to SwipeDirection.W,    // Center-left
            6 to SwipeDirection.E,    // Center-right
            7 to SwipeDirection.N,    // Top-center
            8 to SwipeDirection.S     // Bottom-center
        )

        /** Reverse mapping from SwipeDirection to index */
        val DIRECTION_TO_INDEX = DIRECTION_POSITIONS.entries.associate { it.value to it.key }

        /** Sublabel colour of [setDefaultColors], the dark fallback palette. */
        private const val DEFAULT_SUB_LABEL_COLOR = 0xFFBBBBBB.toInt()

        /** The keyboard theme the magnifier draws with: the active one, or the default theme. */
        private fun activeTheme(context: Context): Theme =
            ThemeProvider.getInstance(context).getTheme(Config.globalConfig()?.themeName ?: Defaults.THEME)
    }

    // Key and mapping data
    private var key: KeyboardData.Key? = null
    private var customMappings: Map<SwipeDirection, ShortSwipeMapping> = emptyMap()

    // Key dimensions for proper aspect ratio
    private var keyWidthUnits: Float = 1.0f
    private var rowHeightUnits: Float = 1.0f

    // Theme and styling
    private var theme: Theme? = null
    private var config: Config? = null

    // Special key font for private use area characters (cursor arrows, etc.)
    private val keyFont: Typeface by lazy {
        Theme.getKeyFont(context)
    }

    // Paints for rendering
    private val keyBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val keyBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
    }
    private val mainLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val subLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    // Paint for labels that need the special key font (arrows, symbols)
    private val specialSubLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = keyFont
    }
    private val directionZonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val directionBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * resources.displayMetrics.density
    }
    private val mappedIndicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val unmappedIndicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * resources.displayMetrics.density
    }

    // Touch handling
    private var hoveredDirection: SwipeDirection? = null
    var onDirectionTapped: ((SwipeDirection) -> Unit)? = null

    // Cached bounds for hit testing
    private val directionBounds = mutableMapOf<SwipeDirection, RectF>()

    /** Reused across onDraw calls to avoid per-frame RectF allocation. */
    private val keyRect = RectF()

    init {
        loadTheme()
        // Enable touch events - required for AndroidView in Compose
        isClickable = true
        isFocusable = true
    }

    /**
     * Load the current theme from ThemeProvider.
     */
    private fun loadTheme() {
        try {
            config = Config.globalConfig()
            theme = activeTheme(context)
            updateColors()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load theme", e)
            setDefaultColors()
        }
    }

    /**
     * Update paint colors based on theme.
     */
    private fun updateColors() {
        val t = theme
        if (t != null) {
            keyBackgroundPaint.color = t.colorKey
            keyBorderPaint.color = t.activatedColor
            mainLabelPaint.color = t.labelColor
            subLabelPaint.color = t.subLabelColor
            mappedIndicatorPaint.color = t.activatedColor
            unmappedIndicatorPaint.color = t.subLabelColor
            directionZonePaint.color = Color.argb(30, 255, 255, 255)
            directionBorderPaint.color = Color.argb(60, 255, 255, 255)
        } else {
            setDefaultColors()
        }
    }

    /**
     * Set default dark theme colors if theme loading fails.
     */
    private fun setDefaultColors() {
        keyBackgroundPaint.color = Color.parseColor("#2D2D2D")
        keyBorderPaint.color = Color.parseColor("#9B59B6")
        mainLabelPaint.color = Color.WHITE
        subLabelPaint.color = DEFAULT_SUB_LABEL_COLOR
        mappedIndicatorPaint.color = Color.parseColor("#9B59B6")
        unmappedIndicatorPaint.color = Color.parseColor("#666666")
        directionZonePaint.color = Color.argb(30, 255, 255, 255)
        directionBorderPaint.color = Color.argb(60, 255, 255, 255)
    }

    /**
     * Set the key to display.
     *
     * @param key The KeyboardData.Key to magnify
     * @param customMappings Custom short swipe mappings for this key
     * @param rowHeight The height of the row containing this key (in keyboard units).
     *                  If not provided, defaults to 1.0 which produces a wider key.
     *                  For typical keyboards where keys are taller than wide, this should
     *                  be greater than key.width (e.g., 1.2 for a 1.0 width key).
     */
    fun setKey(
        key: KeyboardData.Key,
        customMappings: Map<SwipeDirection, ShortSwipeMapping> = emptyMap(),
        rowHeight: Float = 1.0f
    ) {
        this.key = key
        this.customMappings = customMappings
        this.keyWidthUnits = key.width
        this.rowHeightUnits = rowHeight
        Log.d(TAG, "setKey: keyWidth=${key.width}, rowHeight=$rowHeight, aspectRatio=${key.width / rowHeight}")
        requestLayout() // Force re-measure for new aspect ratio
        invalidate()
    }

    /**
     * Set the key to display using just the key code string.
     * This is a simplified version that doesn't require the full KeyboardData.Key object.
     * It shows the key code as the main label and all 8 direction zones.
     *
     * @param keyCode The key code string (e.g., "a", "shift", "space")
     * @param customMappings Custom short swipe mappings for this key
     */
    fun setKeyCode(
        keyCode: String,
        customMappings: Map<SwipeDirection, ShortSwipeMapping> = emptyMap()
    ) {
        // Set the key code as the main label text (we won't have a real Key object)
        this.key = null
        this.keyCodeLabel = keyCode
        this.customMappings = customMappings
        this.keyWidthUnits = 1.0f
        this.rowHeightUnits = 1.0f  // Square for simplified view
        Log.d(TAG, "setKeyCode: keyCode=$keyCode, mappings=${customMappings.size}")
        requestLayout()
        invalidate()
    }

    /** Key code label for simplified mode (when no Key object is available) */
    private var keyCodeLabel: String? = null

    /**
     * Update custom mappings for the current key.
     */
    fun updateMappings(mappings: Map<SwipeDirection, ShortSwipeMapping>) {
        this.customMappings = mappings
        invalidate()
    }

    /**
     * Clear the current key display.
     */
    fun clear() {
        this.key = null
        this.keyCodeLabel = null
        this.customMappings = emptyMap()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val availableWidth = MeasureSpec.getSize(widthMeasureSpec)
        val availableHeight = MeasureSpec.getSize(heightMeasureSpec)

        Log.d(TAG, "onMeasure: widthMode=${modeName(widthMode)}, heightMode=${modeName(heightMode)}")
        Log.d(TAG, "onMeasure: available=${availableWidth}x${availableHeight}")

        // Get key aspect ratio from the stored dimensions
        // keyWidthUnits is the key's width (usually 1.0 for standard keys)
        // rowHeightUnits is the row's height (usually 1.0-1.2 for standard rows)
        // For typical keyboard keys, they are slightly taller than wide
        val aspectRatio = if (rowHeightUnits > 0 && keyWidthUnits > 0) {
            keyWidthUnits / rowHeightUnits
        } else {
            0.85f // Default: keys are typically slightly taller than wide
        }

        Log.d(TAG, "onMeasure: keyWidthUnits=$keyWidthUnits, rowHeightUnits=$rowHeightUnits, aspectRatio=$aspectRatio")

        // Handle cases where parent doesn't provide useful constraints
        val effectiveWidth = if (availableWidth > 0 && widthMode != MeasureSpec.UNSPECIFIED) {
            availableWidth
        } else {
            (300 * resources.displayMetrics.density).toInt() // Default 300dp
        }

        val effectiveHeight = if (availableHeight > 0 && heightMode != MeasureSpec.UNSPECIFIED) {
            availableHeight
        } else {
            (350 * resources.displayMetrics.density).toInt() // Default 350dp
        }

        // Calculate dimensions maintaining aspect ratio
        // aspectRatio = width / height, so:
        // - heightFromWidth = width / aspectRatio
        // - widthFromHeight = height * aspectRatio
        val width: Int
        val height: Int

        val heightFromWidth = (effectiveWidth / aspectRatio).toInt()
        val widthFromHeight = (effectiveHeight * aspectRatio).toInt()

        if (heightFromWidth <= effectiveHeight) {
            // Width is the limiting factor
            width = effectiveWidth
            height = heightFromWidth
        } else {
            // Height is the limiting factor
            height = effectiveHeight
            width = widthFromHeight
        }

        // Ensure minimum size
        val minSize = (100 * resources.displayMetrics.density).toInt()
        val finalWidth = maxOf(width, minSize)
        val finalHeight = maxOf(height, (minSize / aspectRatio).toInt())

        Log.d(TAG, "onMeasure: result=${finalWidth}x${finalHeight}")
        setMeasuredDimension(finalWidth, finalHeight)
    }

    private fun modeName(mode: Int): String = when (mode) {
        MeasureSpec.EXACTLY -> "EXACTLY"
        MeasureSpec.AT_MOST -> "AT_MOST"
        MeasureSpec.UNSPECIFIED -> "UNSPECIFIED"
        else -> "UNKNOWN"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val k = key
        val label = keyCodeLabel

        // Check if we have either a key or a key code label
        if (k == null && label == null) {
            drawEmptyState(canvas)
            return
        }

        // Calculate key bounds (centered with padding). Reuse the field-level
        // RectF instead of allocating one every frame.
        // The shorter side's: a tenth of a space bar's width left its key no height.
        val padding = minOf(width, height) * 0.1f
        keyRect.set(padding, padding, width - padding, height - padding)
        val cornerRadius = 12f * resources.displayMetrics.density

        // Draw key background
        canvas.drawRoundRect(keyRect, cornerRadius, cornerRadius, keyBackgroundPaint)

        // Draw key border
        canvas.drawRoundRect(keyRect, cornerRadius, cornerRadius, keyBorderPaint)

        // Draw direction zones and indicators
        calculateDirectionBounds(keyRect)
        drawDirectionZones(canvas, keyRect)

        // Draw main label (center) - use key object or fall back to keyCodeLabel
        mainLabelWidth = 0f
        if (k != null) {
            drawMainLabel(canvas, k, keyRect)
        } else if (label != null) {
            drawMainLabelText(canvas, label.uppercase(), keyRect)
        }

        // Draw sub-labels (corners and edges) - only if we have a real key or custom mappings
        if (k != null) {
            drawSubLabels(canvas, k, keyRect)
        } else {
            drawSubLabelsFromMappings(canvas, keyRect)
        }
    }

    /**
     * Calculate bounds for each direction zone.
     */
    private fun calculateDirectionBounds(keyRect: RectF) {
        directionBounds.clear()

        val keyW = keyRect.width()
        val keyH = keyRect.height()
        val thirdW = keyW / 3
        val thirdH = keyH / 3

        // Top row
        directionBounds[SwipeDirection.NW] = RectF(
            keyRect.left, keyRect.top,
            keyRect.left + thirdW, keyRect.top + thirdH
        )
        directionBounds[SwipeDirection.N] = RectF(
            keyRect.left + thirdW, keyRect.top,
            keyRect.right - thirdW, keyRect.top + thirdH
        )
        directionBounds[SwipeDirection.NE] = RectF(
            keyRect.right - thirdW, keyRect.top,
            keyRect.right, keyRect.top + thirdH
        )

        // Middle row
        directionBounds[SwipeDirection.W] = RectF(
            keyRect.left, keyRect.top + thirdH,
            keyRect.left + thirdW, keyRect.bottom - thirdH
        )
        // Center is for main label, not a direction
        directionBounds[SwipeDirection.E] = RectF(
            keyRect.right - thirdW, keyRect.top + thirdH,
            keyRect.right, keyRect.bottom - thirdH
        )

        // Bottom row
        directionBounds[SwipeDirection.SW] = RectF(
            keyRect.left, keyRect.bottom - thirdH,
            keyRect.left + thirdW, keyRect.bottom
        )
        directionBounds[SwipeDirection.S] = RectF(
            keyRect.left + thirdW, keyRect.bottom - thirdH,
            keyRect.right - thirdW, keyRect.bottom
        )
        directionBounds[SwipeDirection.SE] = RectF(
            keyRect.right - thirdW, keyRect.bottom - thirdH,
            keyRect.right, keyRect.bottom
        )
    }

    /**
     * Draw the 8 direction zones - only showing hover highlight.
     * No dot indicators since users can see mapped labels directly.
     */
    private fun drawDirectionZones(canvas: Canvas, keyRect: RectF) {
        for ((direction, bounds) in directionBounds) {
            val isHovered = direction == hoveredDirection

            // Draw zone background (subtle highlight if hovered)
            if (isHovered) {
                directionZonePaint.alpha = 80
                canvas.drawRect(bounds, directionZonePaint)
            }
        }
    }

    /**
     * Check if a direction has a mapping (either built-in or custom).
     */
    private fun isMapped(direction: SwipeDirection): Boolean {
        // Check custom mappings first
        if (customMappings.containsKey(direction)) return true

        // Check built-in sub-keys
        val index = DIRECTION_TO_INDEX[direction] ?: return false
        return key?.keys?.getOrNull(index) != null
    }

    /**
     * Draw the main label in the center of the key.
     */
    private fun drawMainLabel(canvas: Canvas, key: KeyboardData.Key, keyRect: RectF) {
        val mainKv = key.keys[0] ?: return
        val label = mainKv.getString()
        drawMainLabelText(canvas, label, keyRect)
    }

    /**
     * Draw the main label text in the center of the key.
     * Used for both full key mode and simplified keyCode mode.
     */
    private fun drawMainLabelText(canvas: Canvas, label: String, keyRect: RectF) {
        mainLabelPaint.textSize = keyRect.height() * 0.35f
        mainLabelPaint.isFakeBoldText = true
        // A key shown by its name ("Backspace") must stay on the key.
        mainLabelPaint.textSize = SubLabelSizing.fitToBudget(
            mainLabelPaint.textSize, mainLabelPaint.measureText(label), keyRect.width() - 2 * subLabelPadding(keyRect))

        val cx = keyRect.centerX()
        val cy = keyRect.centerY() - (mainLabelPaint.descent() + mainLabelPaint.ascent()) / 2

        canvas.drawText(label, cx, cy, mainLabelPaint)
        mainLabelWidth = mainLabelPaint.measureText(label)
    }

    /** Width of the main label drawn this frame — bounds the W/E sublabel slots. */
    private var mainLabelWidth = 0f

    /** What one direction shows: its text, whether in the key font, and its [SubLabelSizing] factor. */
    private class SubLabel(val text: String, val useKeyFont: Boolean, val sizeScale: Float)

    private fun subLabelOf(customMapping: ShortSwipeMapping) =
        SubLabel(customMapping.displayText.take(4), customMapping.useKeyFont, SubLabelSizing.scaleFor(customMapping))

    /**
     * Draw sub-labels in their respective positions.
     */
    private fun drawSubLabels(canvas: Canvas, key: KeyboardData.Key, keyRect: RectF) {
        val labels = mutableMapOf<SwipeDirection, SubLabel>()
        for ((index, direction) in DIRECTION_POSITIONS) {
            // A custom mapping hides the built-in sub-key
            val customMapping = customMappings[direction]
            val subKv = key.keys.getOrNull(index)
            if (customMapping != null) {
                labels[direction] = subLabelOf(customMapping)
            } else if (subKv != null) {
                // Cursor arrows and symbols need the special key font
                labels[direction] = SubLabel(subKv.getString().take(4),
                    subKv.hasFlagsAny(KeyValue.FLAG_KEY_FONT), SubLabelSizing.scaleFor(subKv))
            }
        }
        drawSubLabelBands(canvas, keyRect, labels)
    }

    /**
     * Draw sub-labels from custom mappings only (for simplified keyCode mode).
     * When we don't have a Key object, we can only show custom mappings.
     */
    private fun drawSubLabelsFromMappings(canvas: Canvas, keyRect: RectF) {
        drawSubLabelBands(canvas, keyRect, customMappings.mapValues { subLabelOf(it.value) })
    }

    /** Draw [labels], the top and the bottom three shrunk together where they would meet, as on the keyboard. */
    private fun drawSubLabelBands(canvas: Canvas, keyRect: RectF, labels: Map<SwipeDirection, SubLabel>) {
        val top = bandScale(keyRect, labels, SwipeDirection.NW, SwipeDirection.N, SwipeDirection.NE)
        val bottom = bandScale(keyRect, labels, SwipeDirection.SW, SwipeDirection.S, SwipeDirection.SE)
        for ((direction, label) in labels) {
            val scale = when (direction) {
                SwipeDirection.NW, SwipeDirection.N, SwipeDirection.NE -> top
                SwipeDirection.SW, SwipeDirection.S, SwipeDirection.SE -> bottom
                SwipeDirection.W, SwipeDirection.E -> 1f
            }
            drawSubLabelForDirection(canvas, keyRect, direction, label, scale)
        }
    }

    private fun bandScale(
        keyRect: RectF, labels: Map<SwipeDirection, SubLabel>,
        left: SwipeDirection, centre: SwipeDirection, right: SwipeDirection,
    ): Float {
        fun width(direction: SwipeDirection) =
            labels[direction]?.let { subLabelPaintFor(keyRect, direction, it).measureText(it.text) } ?: 0f
        return SubLabelSizing.bandScale(
            keyRect.width(), subLabelPadding(keyRect), keyRect.width() * SubLabelSizing.SIDE_GAP_FRACTION,
            width(left), width(centre), width(right))
    }

    /** Space between the key's edge and a sublabel; less on a low key, whose rows are close together. */
    private fun subLabelPadding(keyRect: RectF): Float =
        minOf(8f * resources.displayMetrics.density, keyRect.height() * 0.05f)

    /** The paint for [label] in its slot, at the keyboard's size rule: base x scale, then fit the slot. */
    private fun subLabelPaintFor(keyRect: RectF, direction: SwipeDirection, label: SubLabel): Paint {
        // Special font for private use area characters
        val paint = if (label.useKeyFont) specialSubLabelPaint else subLabelPaint
        val size = keyRect.height() * SUB_LABEL_HEIGHT_FRACTION * label.sizeScale
        paint.textSize = size
        paint.textSize = SubLabelSizing.fitToBudget(
            size, paint.measureText(label.text),
            SubLabelSizing.maxWidth(keyRect.width(), subLabelPadding(keyRect), direction.subLabelIndex, mainLabelWidth))
        return paint
    }

    /**
     * Draw a sub-label at the appropriate position for a direction.
     *
     * @param bandScale the shared shrink of the label's row ([SubLabelSizing.bandScale])
     */
    private fun drawSubLabelForDirection(
        canvas: Canvas,
        keyRect: RectF,
        direction: SwipeDirection,
        label: SubLabel,
        bandScale: Float,
    ) {
        val bounds = directionBounds[direction] ?: return
        val padding = subLabelPadding(keyRect)
        val text = label.text
        val paint = subLabelPaintFor(keyRect, direction, label)
        paint.textSize *= bandScale

        // Use same color as default sublabels for visual consistency
        paint.color = theme?.subLabelColor ?: DEFAULT_SUB_LABEL_COLOR

        // Set text alignment based on position
        when (direction) {
            SwipeDirection.NW, SwipeDirection.W, SwipeDirection.SW -> {
                paint.textAlign = Paint.Align.LEFT
            }
            SwipeDirection.NE, SwipeDirection.E, SwipeDirection.SE -> {
                paint.textAlign = Paint.Align.RIGHT
            }
            SwipeDirection.N, SwipeDirection.S -> {
                paint.textAlign = Paint.Align.CENTER
            }
        }

        val x: Float
        val y: Float

        when (direction) {
            SwipeDirection.NW -> { x = bounds.left + padding; y = bounds.top + padding - paint.ascent() }
            SwipeDirection.N -> { x = bounds.centerX(); y = bounds.top + padding - paint.ascent() }
            SwipeDirection.NE -> { x = bounds.right - padding; y = bounds.top + padding - paint.ascent() }
            SwipeDirection.W -> { x = bounds.left + padding; y = bounds.centerY() - (paint.descent() + paint.ascent()) / 2 }
            SwipeDirection.E -> { x = bounds.right - padding; y = bounds.centerY() - (paint.descent() + paint.ascent()) / 2 }
            SwipeDirection.SW -> { x = bounds.left + padding; y = bounds.bottom - padding - paint.descent() }
            SwipeDirection.S -> { x = bounds.centerX(); y = bounds.bottom - padding - paint.descent() }
            SwipeDirection.SE -> { x = bounds.right - padding; y = bounds.bottom - padding - paint.descent() }
        }

        canvas.drawText(text, x, y, paint)
    }

    /**
     * Draw empty state when no key is set.
     */
    private fun drawEmptyState(canvas: Canvas) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.GRAY
            textSize = 16f * resources.displayMetrics.density
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(
            context.getString(R.string.key_magnifier_empty_hint),
            width / 2f,
            height / 2f,
            paint
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        Log.d(TAG, "onTouchEvent: action=${event.action}, x=$x, y=$y, bounds=${directionBounds.size}")

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                hoveredDirection = findDirectionAt(x, y)
                Log.d(TAG, "ACTION_DOWN: hoveredDirection=$hoveredDirection")
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val newHover = findDirectionAt(x, y)
                if (newHover != hoveredDirection) {
                    hoveredDirection = newHover
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val direction = findDirectionAt(x, y)
                Log.d(TAG, "ACTION_UP: direction=$direction, callback=${onDirectionTapped != null}")
                if (direction != null && direction == hoveredDirection) {
                    Log.d(TAG, "Invoking callback for $direction")
                    onDirectionTapped?.invoke(direction)
                }
                hoveredDirection = null
                invalidate()
                // A tap on a direction zone is a click; route it through
                // performClick() so accessibility services announce it.
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                hoveredDirection = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    /**
     * Find which direction zone contains the given point.
     */
    private fun findDirectionAt(x: Float, y: Float): SwipeDirection? {
        for ((direction, bounds) in directionBounds) {
            if (bounds.contains(x, y)) {
                return direction
            }
        }
        return null
    }

    /**
     * Get the current sub-key label for a direction (built-in or custom).
     */
    fun getLabelForDirection(direction: SwipeDirection): String? {
        // Custom mapping takes precedence
        customMappings[direction]?.let { return it.displayText }

        // Check built-in sub-key
        val index = DIRECTION_TO_INDEX[direction] ?: return null
        return key?.keys?.getOrNull(index)?.getString()?.take(4)
    }

    /**
     * Get all currently mapped directions (both built-in and custom).
     */
    fun getMappedDirections(): Set<SwipeDirection> {
        val mapped = mutableSetOf<SwipeDirection>()

        // Add custom mappings
        mapped.addAll(customMappings.keys)

        // Add built-in sub-keys
        DIRECTION_POSITIONS.forEach { (index, direction) ->
            if (key?.keys?.getOrNull(index) != null) {
                mapped.add(direction)
            }
        }

        return mapped
    }
}
