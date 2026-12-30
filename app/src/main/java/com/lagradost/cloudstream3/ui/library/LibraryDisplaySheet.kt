package com.lagradost.cloudstream3.ui.library

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.tabs.TabLayout
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.UIHelper.getSpanCount
import com.lagradost.cloudstream3.utils.UIHelper.isLibraryList
import com.lagradost.cloudstream3.utils.UIHelper.setShowLibraryCount
import com.lagradost.cloudstream3.utils.UIHelper.showContinueButton
import com.lagradost.cloudstream3.utils.UIHelper.showLibraryCount
import com.lagradost.cloudstream3.utils.UIHelper.setLibraryList
import com.lagradost.cloudstream3.utils.UIHelper.setShowContinueButton
import com.lagradost.cloudstream3.utils.UIHelper.setSpanCount
import com.lagradost.cloudstream3.utils.txt

/**
 * The library's display sheet, copied from the Aniyomi screen he pointed at: the same three ideas -
 * how the grid looks, what is filtered, and how it is ordered - in one sheet over the library.
 *
 * Only controls that change something here are in it. A switch that draws and does nothing is the
 * failure he described, so the tabs carry what our library can really do today: the column count
 * and the sort. The rest follows when the settings behind them exist.
 */
class LibraryDisplaySheet : BottomSheetDialogFragment() {

    /** What the sheet needs from the page that opened it. */
    var sortingMethods: List<Pair<String, () -> Unit>> = emptyList()
    var currentSortName: String? = null
    var onColumnsChanged: () -> Unit = {}

    /**
     * Whether the page that opened this sheet has the library bar. The count line and the continue
     * button live only there, so a page without it does not offer switches that move nothing.
     */
    var hostHasLibraryBar: Boolean = true

    /** Called once when the sheet closes; a host that rebuilds on every press would tear it down. */
    var onSheetClosed: () -> Unit = {}

    /**
     * What the page told this sheet, kept across a rotation.
     *
     * The sheet is restored by the FragmentManager, not recreated by its host, so plain properties
     * came back at their defaults: opened from home and rotated, it offered the count line, the
     * list mode and the continue button on a page with no library bar - the switch that does
     * nothing he named - and opened from the library and rotated, the sort tab came back empty.
     * The two values that are plain data are saved here; the sort callbacks cannot be, so the host
     * hands them back through [reattach] when it is recreated.
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.let { state ->
            hostHasLibraryBar = state.getBoolean(KEY_HOST_BAR, hostHasLibraryBar)
            currentSortName = state.getString(KEY_SORT_NAME)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_HOST_BAR, hostHasLibraryBar)
        outState.putString(KEY_SORT_NAME, currentSortName)
    }

    /**
     * The host's own sort list, handed back after the sheet was restored by a rotation. The view is
     * rebuilt from it, so the sort tab is what it was before the screen turned.
     */
    fun reattach(sorts: List<Pair<String, () -> Unit>>, currentName: String?) {
        sortingMethods = sorts
        currentSortName = currentName
        // Only the sort rows are repainted: the tabs and the three switches were already drawn from
        // the restored host-bar flag, and adding tabs again would double them.
        val root = view ?: return
        paintSorts(root)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.sheet_library_display, container, false)

    override fun onDismiss(dialog: android.content.DialogInterface) {
        super.onDismiss(dialog)
        onSheetClosed()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val tabs = view.findViewById<TabLayout>(R.id.display_tabs)
        val displayPage = view.findViewById<View>(R.id.display_page_display)
        val sortPage = view.findViewById<View>(R.id.display_page_sort)

        // The display sheet has a switch of its own: off leaves this as the sort dialog it
        // replaced, which is what the library had before the sheet existed. A page that only has
        // the display tab - the home preview - has nothing left to offer then, so it closes
        // instead of opening on an empty sheet.
        val displayOn = com.lagradost.cloudstream3.utils.FeatureFlags.isOn(
            com.lagradost.cloudstream3.utils.FeatureFlags.LIBRARY_DISPLAY_SHEET
        )
        if (!displayOn && sortingMethods.isEmpty()) {
            dismissAllowingStateLoss()
            return
        }
        val pages = mutableListOf<View>()
        if (displayOn) {
            tabs.addTab(tabs.newTab().setText(R.string.display_tab_display))
            pages += displayPage
        }
        // The sort tab is the library's own sort list; a page that has none - the home preview -
        // gets the display tab alone rather than a tab full of sorts that mean nothing there.
        if (sortingMethods.isNotEmpty()) {
            tabs.addTab(tabs.newTab().setText(R.string.display_tab_sort))
            pages += sortPage
        }
        fun show(which: Int) {
            // By the tab that is actually there, not by its old position: with the display tab
            // gone the sort tab is the first one.
            pages.forEachIndexed { index, page ->
                page.visibility = if (index == which) View.VISIBLE else View.GONE
            }
        }
        show(0)
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = show(tab.position)
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })

        // The column count: the same number the grid reads, so the posters change as he presses.
        val count = view.findViewById<TextView>(R.id.display_columns_value)
        var columns = requireContext().getSpanCount()
        fun paint() {
            count.text = columns.toString()
        }
        paint()
        view.findViewById<ImageButton>(R.id.display_columns_less).setOnClickListener {
            columns = (columns - 1).coerceAtLeast(2)
            requireContext().setSpanCount(columns)
            paint()
            onColumnsChanged()
        }
        view.findViewById<ImageButton>(R.id.display_columns_more).setOnClickListener {
            columns = (columns + 1).coerceAtMost(8)
            requireContext().setSpanCount(columns)
            paint()
            onColumnsChanged()
        }

        // The count line: how many titles the library is holding.
        val countSwitch = view.findViewById<android.widget.Switch>(R.id.display_show_count)
        countSwitch.isVisible = hostHasLibraryBar
        countSwitch.isChecked = requireContext().showLibraryCount()
        countSwitch.setOnCheckedChangeListener { _, checked ->
            requireContext().setShowLibraryCount(checked)
            onColumnsChanged()
        }

        // Grid or list: one poster per row, applied through the same span count the grid reads.
        val listSwitch = view.findViewById<android.widget.Switch>(R.id.display_list_mode)
        // Only the library can draw the list row, so on a page without the library bar this
        // switch would change nothing visible.
        listSwitch.isVisible = hostHasLibraryBar
        listSwitch.isChecked = requireContext().isLibraryList()
        listSwitch.setOnCheckedChangeListener { _, checked ->
            requireContext().setLibraryList(checked)
            onColumnsChanged()
        }

        // The continue button: whether the library offers the jump back to what he was watching.
        val continueSwitch = view.findViewById<android.widget.Switch>(R.id.display_show_continue)
        continueSwitch.isVisible = hostHasLibraryBar
        continueSwitch.isChecked = requireContext().showContinueButton()
        continueSwitch.setOnCheckedChangeListener { _, checked ->
            requireContext().setShowContinueButton(checked)
            onColumnsChanged()
        }

        // The sort: the library's own list, and the same call its old dialog made.
        paintSorts(view)
    }

    private fun paintSorts(view: View) {
        val sortList = view.findViewById<LinearLayout>(R.id.display_sort_list)
        sortList.removeAllViews()
        sortingMethods.forEach { (label, apply) ->
            val row = RadioButton(requireContext()).apply {
                text = label
                isChecked = label == currentSortName
                setOnClickListener {
                    apply()
                    dismiss()
                }
            }
            sortList.addView(row)
        }
    }

    private companion object {
        const val KEY_HOST_BAR = "library_display_host_bar"
        const val KEY_SORT_NAME = "library_display_sort_name"
    }
}
