package com.lagradost.cloudstream3.ui.home

import android.view.View
import android.view.ViewGroup

/**
 * The home header's hero block, in one place.
 *
 * The bell and the search field live inside this block, and hiding the block whole took them off
 * the screen in exactly the states they were added for: with the "none" provider, or a home page
 * that was still loading or had failed, the bell and the search field went with the hero and the
 * new-episodes page could not be reached from Home at all. So the block stays visible and only the
 * hero's own children are hidden; with nothing to show it wraps its own children and collapses to
 * the height of the bar that holds the bell, the search field and the profile button.
 *
 * It is its own object so the render test drives the same function the app does: a screenshot
 * cannot then show a state the code does not produce.
 */
internal object HomeHeroBlock {
    fun show(
        block: ViewGroup,
        titleHolder: View?,
        alternativeAccount: View?,
        show: Boolean,
        blockHeightPx: Int,
        isPhone: Boolean,
    ) {
        // The television's block is a full-height overlay that carries its own text and whose bell
        // sits outside it, so nothing there changes.
        if (!isPhone) {
            block.visibility = if (show) View.VISIBLE else View.INVISIBLE
            return
        }
        block.visibility = View.VISIBLE
        titleHolder?.visibility = if (show) View.VISIBLE else View.GONE
        // The second profile button under the bar exists only because the block used to vanish
        // with the hero. The bar's own profile button is always on screen now, so it stays hidden.
        alternativeAccount?.visibility = View.GONE
        val height = if (show) blockHeightPx else ViewGroup.LayoutParams.WRAP_CONTENT
        val params = block.layoutParams
        if (params.height != height) {
            params.height = height
            block.layoutParams = params
        }
    }
}
