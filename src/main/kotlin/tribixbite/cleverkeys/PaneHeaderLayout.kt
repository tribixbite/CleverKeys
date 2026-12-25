package tribixbite.cleverkeys

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout

/**
 * The top of the emoji and GIF panes: the search bar (first child) over the category tabs (second),
 * or side by side on a phone in landscape. The pane there is as low as
 * [RotationHeightClamp.PANE_FLOOR_DP], and the two rows left the grid 29 dp, less than one row of
 * emoji (Pixel 8 Pro and Saga, 2026-12-24). A taller pane would take the height from the app, which
 * Chrome answers by dropping the field ([RotationHeightClamp]). Decided at each measure, so an open
 * pane follows a rotation; the clipboard pane does the same ([ClipboardPaneLayout]).
 */
class PaneHeaderLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val search = getChildAt(0)
        val tabs = getChildAt(1)
        if (search != null && tabs != null) {
            val widthDp = (MeasureSpec.getSize(widthMeasureSpec) / resources.displayMetrics.density).toInt()
            val oneRow = isOneRow(widthDp, resources.configuration.screenHeightDp)
            val wanted = if (oneRow) HORIZONTAL else VERTICAL
            if (orientation != wanted) orientation = wanted
            val barHeight = search.layoutParams.height
            place(search, oneRow, SEARCH_SHARE, barHeight)
            place(tabs, oneRow, TABS_SHARE, if (oneRow) barHeight else LayoutParams.WRAP_CONTENT)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Assigns layout params only when they differ, so measuring never loops on requestLayout. */
    private fun place(view: View, oneRow: Boolean, share: Float, height: Int) {
        val width = if (oneRow) 0 else LayoutParams.MATCH_PARENT
        val weight = if (oneRow) share else 0f
        val params = view.layoutParams as LayoutParams
        if (params.width == width && params.height == height && params.weight == weight) return
        params.width = width
        params.height = height
        params.weight = weight
        view.layoutParams = params
    }

    companion object {
        /** Under this width the search field and twelve tabs are too narrow in one row. */
        private const val ONE_ROW_MIN_WIDTH_DP = 600

        /** Screens at least this tall have room for both rows (as [PanePagerArrows.barHeightDp]). */
        private const val TALL_SCREEN_DP = 480

        private const val SEARCH_SHARE = 1f
        private const val TABS_SHARE = 2f

        /** Whether a header [widthDp] wide puts search and tabs in one row on a screen [screenHeightDp] tall. */
        fun isOneRow(widthDp: Int, screenHeightDp: Int): Boolean =
            widthDp >= ONE_ROW_MIN_WIDTH_DP && screenHeightDp < TALL_SCREEN_DP
    }
}
