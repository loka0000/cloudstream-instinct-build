package com.lagradost.cloudstream3.ui.player

import android.content.Context
import android.view.View
import android.view.ViewGroup
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.R

/**
 * The player's bottom row, his to arrange.
 *
 * Every button the player has lives in this list. The strip shows the ones he has put there, in the
 * order he put them, and a «⋮» at the end lists everything else: a long press on a row in that list
 * adds it. A long press on a button that is already in the strip offers «إخفاء» inside the options
 * that button already has, so nothing about a button's own long press changes - it gains one line.
 *
 * The choice is kept per install and survives restarts. It is a separate preference from the switch
 * that hides the button names: hiding a button removes it, hiding names only takes the words away,
 * and the two must never fight over one key.
 */
object PlayerButtonStrip {
    /** Where the buttons he took out are kept. */
    private const val PREFS = "player_button_strip"

    /** The one key: the buttons he has hidden, by their stable names. */
    private const val HIDDEN = "hidden"

    /** Every button the player's row can hold, in the order it had before he could arrange it. */
    enum class Button(val key: String, val viewId: Int) {
        LOCK("lock", R.id.player_lock),
        ROTATE("rotate", R.id.player_rotate_btt),
        RESIZE("resize", R.id.player_resize_btt),
        SPEED("speed", R.id.player_speed_btt),
        SUBTITLE_OFFSET("subtitle_offset", R.id.player_subtitle_offset_btt),
        TRANSLATE("translate", R.id.player_translate_btt),
        SOURCES("sources", R.id.player_sources_btt),
        TRACKS("tracks", R.id.player_tracks_btt),
        COMPRESSOR("compressor", R.id.player_compressor_btt),
        BLACKOUT("blackout", R.id.player_blackout_btt),
        PRELOAD("preload", R.id.player_preload_btt),
        SKIP_OP("skip_op", R.id.player_skip_op),
        SKIP_EPISODE("skip_episode", R.id.player_skip_episode),
    }

    private val prefs: android.content.SharedPreferences by lazy {
        CloudStreamApp.context!!.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /**
     * The buttons a player shows before he has arranged anything.
     *
     * The strip is one row on a phone: at 360dp the player's thirteen buttons wrap to three lines
     * and the bottom bar then covers two thirds of the picture, which pushed the skip chips into
     * the middle of the screen. The row keeps the buttons the player leads with, and every other
     * button is one press away in the «⋮» list.
     */
    private val defaultVisible = listOf(
        // The six he already presses on his phone, in the player's own order: قفل، تدوير، تغيير
        // الحجم، ترجمة آلية، مصدر، شريط أسود. The row he knows must not disappear on him when he
        // installs; everything else is in «⋮» and he can pull it back.
        Button.LOCK,
        Button.ROTATE,
        Button.RESIZE,
        Button.TRANSLATE,
        Button.SOURCES,
        Button.BLACKOUT,
    )

    /** The buttons in the strip: every one he has not taken out, in the player's own order. */
    fun visible(): List<Button> = decode(prefs.getString(HIDDEN, null))

    /** Takes a button out of the strip. The «⋮» list is the way back in. */
    fun hide(button: Button) {
        save(hideIn(visible(), button))
    }

    /** Puts a button back into the strip, in the place the player gives it. */
    fun show(button: Button) {
        save(showIn(visible(), button))
    }

    /**
     * Stores which buttons he took out, never which ones are left.
     *
     * Storing the buttons that remain looked the same and was wrong: a button the player gains in
     * a later build is missing from that list, so it read as one he had hidden and never appeared.
     * A hidden button is the only thing worth remembering, and everything else shows.
     */
    private fun save(visibleButtons: List<Button>) {
        val hidden = Button.entries.filter { it !in visibleButtons }
        prefs.edit().putString(HIDDEN, encode(hidden)).apply()
    }

    /**
     * The strip from the stored hidden keys: every button the player has, minus the ones he took
     * out. A key that no longer names a button is dropped, and a button the player gained later is
     * simply not in the list, so it shows.
     */
    internal fun decode(hiddenKeys: String?): List<Button> {
        // Nothing stored means he has never arranged the strip: it starts with the row above.
        if (hiddenKeys == null) return defaultVisible
        if (hiddenKeys.isBlank()) return Button.entries.toList()
        val hidden = hiddenKeys.split(',')
            .filter { it.isNotBlank() }
            .mapNotNull { key -> Button.entries.firstOrNull { it.key == key } }
        return Button.entries.filter { it !in hidden }
    }

    internal fun encode(buttons: List<Button>): String =
        buttons.distinct().joinToString(",") { it.key }

    internal fun hideIn(buttons: List<Button>, button: Button): List<Button> =
        buttons.filter { it != button }

    internal fun showIn(buttons: List<Button>, button: Button): List<Button> =
        if (button in buttons) buttons else buttons + button

    /**
     * The player's own show/hide for a button the strip also owns.
     *
     * The player decides whether a button has anything to offer right now: a skip button with
     * nothing to skip, a tracks button with one track. The strip decides whether he keeps the
     * button at all. Both must hold, so a button he hid stays hidden when the player's update loop
     * would show it again, and one he kept comes back when there is something for it.
     */
    fun apply(view: View?, wanted: Boolean) {
        view ?: return
        view.visibility = if (wanted && !isHiddenByStrip(view)) View.VISIBLE else View.GONE
    }

    /** True for a button the strip itself took out of the row. */
    fun isHiddenByStrip(view: View): Boolean =
        view.getTag(R.id.player_button_strip_tag) == true

    /** The name a button shows, which is also the name the «⋮» list gives it. */
    fun label(view: View): String =
        (view as? android.widget.TextView)?.text?.toString()?.takeIf { it.isNotBlank() }
            ?: view.contentDescription?.toString()
            ?: ""
}

/**
 * A row of views that wraps onto another line instead of scrolling sideways.
 *
 * The strip used to be one horizontal line he had to scroll; with buttons he can add, it has to grow
 * downwards. Every child is measured once and placed left to right, and a child that does not fit on
 * the line starts the next one.
 */
class WrappingRowLayout @JvmOverloads constructor(
    context: Context,
    attrs: android.util.AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ViewGroup(context, attrs, defStyleAttr) {

    /** Which line each child was put on, so layout does not have to guess again. */
    private var lines = IntArray(0)
    private var lineCount = 1

    /**
     * Applies the strip's own set as soon as the row is inflated.
     *
     * The player applies it again when it wires the buttons, but every other place the row is
     * drawn - the screenshot test, a preview - must see the same row the player shows, or a
     * picture of it is a picture of something that never appears on the phone.
     */
    override fun onFinishInflate() {
        super.onFinishInflate()
        val shown = PlayerButtonStrip.visible()
        PlayerButtonStrip.Button.entries.forEach { button ->
            val view = findViewById<View>(button.viewId) ?: return@forEach
            if (button !in shown) view.visibility = View.GONE
        }
    }

    override fun generateDefaultLayoutParams(): LayoutParams =
        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

    override fun generateLayoutParams(attrs: android.util.AttributeSet?): LayoutParams =
        LayoutParams(context, attrs)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val available = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val childSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        // First pass: every child at its natural size, and the line it lands on.
        if (lines.size < childCount) lines = IntArray(childCount)
        var lineWidth = 0
        var line = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) {
                lines[index] = -1
                continue
            }
            child.measure(childSpec, childSpec)
            if (lineWidth > 0 && lineWidth + child.measuredWidth > available) {
                line++
                lineWidth = 0
            }
            lines[index] = line
            lineWidth += child.measuredWidth
        }
        lineCount = line + 1

        // A child that asks to match the row's height has none of its own yet: give it the tallest
        // of the children that do, which is what match_parent meant in the fixed-height row.
        val lineHeights = IntArray(lineCount)
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val row = lines.getOrNull(index) ?: -1
            if (row < 0) continue
            lineHeights[row] = maxOf(lineHeights[row], child.measuredHeight)
        }
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val row = lines.getOrNull(index) ?: -1
            if (row < 0) continue
            if (child.layoutParams.height == LayoutParams.MATCH_PARENT && child.measuredHeight == 0) {
                child.measure(
                    childSpec,
                    MeasureSpec.makeMeasureSpec(lineHeights[row], MeasureSpec.EXACTLY),
                )
            }
        }

        var totalHeight = paddingTop + paddingBottom
        for (row in 0 until lineCount) totalHeight += lineHeights[row]
        setMeasuredDimension(width, totalHeight)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val available = (r - l - paddingLeft - paddingRight).coerceAtLeast(0)
        val lineHeights = IntArray(lineCount)
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val row = lines.getOrNull(index) ?: -1
            if (row < 0) continue
            lineHeights[row] = maxOf(lineHeights[row], child.measuredHeight)
        }
        var x = paddingLeft
        var y = paddingTop
        var currentLine = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val row = lines.getOrNull(index) ?: -1
            if (row < 0) continue
            if (row != currentLine) {
                currentLine = row
                x = paddingLeft
                y += lineHeights[row - 1]
            }
            val width = child.measuredWidth
            val height = child.measuredHeight
            if (x > paddingLeft && x + width > paddingLeft + available) {
                x = paddingLeft
            }
            child.layout(x, y, x + width, y + height)
            x += width
        }
    }
}
