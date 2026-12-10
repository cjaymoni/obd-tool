package com.obdreader.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.WindowInsets
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.util.TypedValue
import com.obdreader.app.CarStatus.Level
import com.obdreader.app.ObdController.State
import kotlin.math.abs
import kotlin.math.min

// Onboarding (Welcome → What do you drive → Your car → Connect → First check) and saved cars
// (Which car today, My cars, the "unsaved car" prompt). UI only: every change goes through ObdController.

// Shared pieces ----------------------------------------------------------------------------------

/** Onboarding progress: done and upcoming steps are dots, the current one a short bar. */
fun Ui.stepDots(step: Int, of: Int = 4): View = hbox(4) {
    for (i in 1..of) add(View(c).apply {
        background = shape(color(if (i <= step) R.color.ink else R.color.btn_outline_stroke), 3f)
    }, width = if (i == step) 24 else 6, height = 6)
    contentDescription = "Step $step of $of"
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
}

/** Header for setup screens: back on the left (or nothing), something centred, something on the right. */
fun Ui.setupHeader(onBack: (() -> Unit)?, centre: View? = null, right: View? = null): View = hbox {
    setPadding(dp(24), dp(16), dp(24), 0)
    add(onBack?.let { roundButton(R.drawable.ic_back, "Back", onClick = it) } ?: View(c), width = 44, height = 44)
    add(FrameLayout(c).apply {
        if (centre != null) addView(centre, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    }, weight = 1f)
    add(right ?: View(c), width = if (right == null) 44 else null, height = if (right == null) 44 else null)
}

/** Big title with a short line under it. */
fun Ui.intro(title: String, lede: String?, center: Boolean = false): View = vbox(8) {
    add(title(title).apply { if (center) gravity = Gravity.CENTER_HORIZONTAL })
    if (lede != null) add(body(lede, R.color.text_secondary).apply { if (center) gravity = Gravity.CENTER_HORIZONTAL })
}

/**
 * A setup page: header, then content, then the actions at the bottom of the screen when the content is
 * short (the host's scroll view fills the window), or after the content when it's long. [centred] puts short
 * content in the middle of the space above the actions instead of at the top.
 */
fun Ui.setupPage(
    header: View?,
    content: LinearLayout.() -> Unit,
    actions: LinearLayout.() -> Unit = {},
    centred: Boolean = false,
): View = vbox {
    if (header != null) add(header)
    if (centred) add(View(c), weight = 1f)
    add(vbox(12) {
        setPadding(dp(16), dp(24), dp(16), 0)
        tag = PAGE_TAG
        content()
    })
    add(View(c), weight = 1f)
    add(vbox(8) { setPadding(dp(16), dp(24), dp(16), dp(4)); actions() })
}

/** A plain 48dp text button (the design's secondary action under the main one). */
fun Ui.textButton(s: String, colorRes: Int = R.color.text, onClick: () -> Unit): View =
    text(s, 15f, colorRes, Ui.Weight.MEDIUM, center = true).apply {
        minHeight = dp(48)
        background = pressable(shape(Color.TRANSPARENT, 24f))
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
    }

/** A body type's picture from the side, in [colour] (a saved car's colour, or the one being picked). */
fun Ui.vehicleImage(type: VehicleType, w: Int, h: Int, colour: CarColour = CarColour.DEFAULT): ImageView = ImageView(c).apply {
    setImageDrawable(CarPictures.drawable(c, type.side[colour], widthPx = dp(w)))
    scaleType = ImageView.ScaleType.FIT_CENTER
    adjustViewBounds = false
    layoutParams = LinearLayout.LayoutParams(dp(w), dp(h))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

/** Soft white glow behind a picture (the design's radial highlight). */
fun Ui.glow(): GradientDrawable = GradientDrawable().apply {
    gradientType = GradientDrawable.RADIAL_GRADIENT
    colors = intArrayOf(color(R.color.surface), alpha(color(R.color.surface), 0f))
    gradientRadius = dp(170).toFloat()
}

/** On / off switch in the design's style (ink track when on). Reads as a switch to TalkBack. */
fun Ui.setupToggle(on: Boolean, description: String, onChange: (Boolean) -> Unit): View = FrameLayout(c).apply {
    var state = on
    val knob = View(c).apply { background = shape(color(R.color.surface), 13f); elevation = dp(1).toFloat() }
    addView(knob, FrameLayout.LayoutParams(dp(26), dp(26)))
    fun paint() {
        background = shape(color(if (state) R.color.ink else R.color.btn_outline_stroke), 16f)
        (knob.background as GradientDrawable).setColor(color(if (state) R.color.on_ink else R.color.surface))
        (knob.layoutParams as FrameLayout.LayoutParams).gravity = (if (state) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
        knob.requestLayout()
    }
    setPadding(dp(3), dp(3), dp(3), dp(3))
    paint()
    contentDescription = description
    isClickable = true; isFocusable = true
    setOnClickListener { state = !state; paint(); onChange(state) }
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = android.widget.Switch::class.java.name
            info.isCheckable = true; info.isChecked = state
        }
    }
    layoutParams = LinearLayout.LayoutParams(dp(52), dp(32))
}

/** Small spinning circle (a step in progress). */
fun Ui.spinner(sizeDp: Int = 20): View = ProgressBar(c).apply {
    isIndeterminate = true
    indeterminateTintList = ColorStateList.valueOf(color(R.color.text))
    layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

/** "Toyota Corolla · 2014" (without the year when [withYear] is false), or null when there's nothing to add to the name. */
fun carDetail(car: Car, withYear: Boolean = true): String? = listOfNotNull(
    listOfNotNull(car.make, car.model).filter { !car.name.contains(it, ignoreCase = true) }.joinToString(" ").ifEmpty { null },
    car.year?.toString()?.takeIf { withYear && it !in car.name },
).joinToString(" · ").ifEmpty { null }

/** How a saved car looked at its last check: a short status and its level (for the dot and text colour). */
fun carHealth(carId: String, history: List<CheckRecord>): Pair<String, Level> {
    val last = history.firstOrNull { !it.demo && it.carId == carId } ?: return "Not checked yet" to Level.UNKNOWN
    val n = last.codes.size
    val stored = last.dtcs.any { it.kind == Dtc.Kind.STORED } || last.milOn == true
    return when {
        n == 0 && last.milOn == true -> "Warning light on" to Level.CRITICAL
        n == 0 -> "All good" to Level.GOOD
        stored -> CarStatus.plural(n, "issue") to Level.CRITICAL
        else -> CarStatus.plural(n, "issue") to Level.ATTENTION
    }
}

/** Status line with a coloured dot (red / amber / green / grey keep their fixed meanings). */
fun Ui.statusLine(s: String, level: Level, medium: Boolean = true): View = hbox(6) {
    add(dot(color(CarStatus.fill(level)), 6))
    add(text(s, 12f, CarStatus.textColor(level), if (medium) Ui.Weight.MEDIUM else Ui.Weight.REGULAR, maxLines = 1))
}

/** Starts "add a car": pick its type, then its details; afterwards the app comes back to [returnTo]. */
fun startAddCar(a: MainActivity, returnTo: Screen?, connectedCar: Boolean = false) =
    a.push(VehicleTypeScreen(a, VehicleType.DEFAULT, CarColour.DEFAULT, step = null, cta = "Continue") { t, colour ->
        a.push(AddCarScreen(a, AddCarScreen.Mode.ADD, t, colour, connectedCar = connectedCar, returnTo = returnTo))
    })

// Unsaved car prompt -----------------------------------------------------------------------------

/**
 * A real car is connected that matches no saved car. Offers the likely saved car first ("Is this
 * Mum's Corolla?"), else to save it or to say which saved car it is. [onNo] shows the second question.
 */
fun Ui.unsavedCarPrompt(a: MainActivity, skipLikely: Boolean, returnTo: Screen?, onNo: () -> Unit, close: () -> Unit): View = vbox(12) {
    val likely = a.ctl.likelyCar?.takeUnless { skipLikely }
    if (likely != null) {
        add(hbox(14) {
            add(vehicleImage(Vehicles.of(a, likely.id), 72, 48, Vehicles.colour(a, likely.id)))
            add(vbox(4) {
                add(text("Is this ${likely.name}?", 20f, weight = Ui.Weight.MEDIUM))
                add(note("This adapter was last used with it."))
            }, weight = 1f)
        })
        add(button("Yes, it's ${likely.name}") { close(); a.ctl.selectCar(likely.id) })
        add(button("No, it's another car", Ui.Btn.QUIET, onClick = onNo))
        return@vbox
    }
    val saved = a.ctl.cars()
    add(text("This car isn't saved yet", 20f, weight = Ui.Weight.MEDIUM))
    add(body("Save it so its checks stay together.", R.color.text_secondary))
    add(button("Save this car") { close(); startAddCar(a, returnTo, connectedCar = true) })
    if (saved.isNotEmpty() && a.top !is ChooseCarScreen) add(button("It's one of my cars", Ui.Btn.QUIET) { close(); a.push(ChooseCarScreen(a)) })
}

/** The prompt as a bottom sheet (shown once per connection by the host, or from Profile). */
fun showUnsavedCarPrompt(a: MainActivity, skipLikely: Boolean = false) {
    if (!a.ctl.unsavedCarConnected) return
    a.sheet { dismiss ->
        vbox(12) {
            add(unsavedCarPrompt(a, skipLikely, a.top, onNo = { dismiss(); showUnsavedCarPrompt(a, skipLikely = true) }, close = dismiss))
            add(textButton("Not now") { dismiss() })
        }
    }
}

// Welcome ----------------------------------------------------------------------------------------

/** The first page: a full-screen photo, the app's name, one title, one line and Get started. Dark in both themes. */
class WelcomeScreen(a: MainActivity) : Screen(a), FullBleed {
    override val scrolls = false
    private var bars: SystemBars? = null

    override fun refreshesOn(e: Ev) = false

    override fun build(): View = with(ui) {
        (bars ?: SystemBars(a).also { bars = it }).paint(color(R.color.photo_ground), darkIcons = false)
        val brand = hbox(10) {
            gravity = Gravity.CENTER
            add(iconTile(R.drawable.ic_pulse, R.color.on_brand, color(R.color.brand), size = 32, iconSize = 20, radius = 10f))
            add(text(c.getString(R.string.app_name), 18f, R.color.on_photo, Ui.Weight.MEDIUM, maxLines = 1))
        }
        val words = vbox(16) {
            gravity = Gravity.CENTER_HORIZONTAL
            add(text("Know what your car is telling you", 34f, R.color.on_photo, Ui.Weight.MEDIUM, center = true, spacing = 1.02f)
                .apply { letterSpacing = -0.02f })
            add(text("Plug a small adapter into your car. We explain any issues in plain words.", 16f, R.color.on_photo_muted,
                center = true, spacing = 1.2f))
            add(View(c), height = 8)
            add(button("Get started", Ui.Btn.BRAND) {
                // Android's question about alerts comes up over step 1
                a.askNotificationsInSetup()
                a.push(VehicleTypeScreen(a, VehicleType.DEFAULT, CarColour.DEFAULT, step = 1, cta = "Continue") { t, colour ->
                    a.push(AddCarScreen(a, AddCarScreen.Mode.ONBOARDING, t, colour))
                })
            })
        }
        val scrim = color(R.color.photo_scrim)
        fun fade(vararg alphas: Float) = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            alphas.map { alpha(scrim, it) }.toIntArray())
        FrameLayout(c).apply {
            setBackgroundColor(color(R.color.photo_ground))
            addView(ImageView(c).apply {
                setImageResource(R.drawable.welcome_bg)
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(-1, -1))
            // fades that keep the white words readable on any photo
            addView(View(c).apply { background = fade(0.55f, 0f) }, FrameLayout.LayoutParams(-1, dp(200), Gravity.TOP))
            addView(View(c).apply { background = fade(0f, 0.72f, 0.92f) }, FrameLayout.LayoutParams(-1, dp(480), Gravity.BOTTOM))
            addView(FrameLayout(c).apply {
                addView(brand, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(24) })
                addView(words, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                    leftMargin = dp(24); rightMargin = dp(24); bottomMargin = dp(32)
                })
                // from Android 15 the page is under the system bars: keep the words clear of them
                if (Build.VERSION.SDK_INT >= 35) setOnApplyWindowInsetsListener { v, insets ->
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                    insets
                }
            }, FrameLayout.LayoutParams(-1, -1))
        }
    }

    override fun onLeave() {
        bars?.restore(); bars = null
    }
}

// What do you drive? -----------------------------------------------------------------------------

/**
 * Pick a body type and its paint colour: a big picture of the choice over a row of all ten, then a row of colours
 * (every picture follows the colour). [step] shows onboarding dots (null = not onboarding); [onContinue] gets the
 * choice.
 */
class VehicleTypeScreen(
    a: MainActivity,
    initial: VehicleType,
    initialColour: CarColour,
    private val step: Int?,
    private val cta: String,
    private val onContinue: (VehicleType, CarColour) -> Unit,
) : Screen(a) {
    private var picked = initial
    private var colour = initialColour
    override fun refreshesOn(e: Ev) = false

    override fun build(): View = with(ui) {
        // sized by the stage below; the screen's width only sets how sharp the photo is loaded
        val stageDp = (c.resources.displayMetrics.run { widthPixels / density } * STAGE_WIDTH).toInt()
        val stagePicture = vehicleImage(picked, stageDp, stageDp * 2 / 3, colour)
        val stageLabel = text(picked.label, 20f, weight = Ui.Weight.MEDIUM, center = true)
        val tiles = mutableMapOf<VehicleType, LinearLayout>()
        val swatches = mutableMapOf<CarColour, View>()
        fun paintStage() {
            stagePicture.setImageDrawable(CarPictures.drawable(c, picked.side[colour]))
            stageLabel.text = picked.label
        }
        fun paintTiles() {
            tiles.forEach { (t, v) ->
                paintTile(v, t == picked)
                (v.getChildAt(0) as ImageView).setImageDrawable(CarPictures.drawable(c, t.side[colour], widthPx = dp(84)))
            }
            swatches.forEach { (col, v) -> paintSwatch(v, col.swatch, col == colour) }
        }
        fun paint() { paintStage(); paintTiles() }
        // a new type: the tiles follow at once, the big picture drives in from that side
        fun choose(t: VehicleType) {
            if (t == picked) return
            val dir = if (t.ordinal > picked.ordinal) 1 else -1
            picked = t
            paintTiles()
            tiles[t]?.let { tile -> (tile.parent?.parent as? HorizontalScrollView)?.smoothScrollTo(tile.left - dp(16), 0) }
            Motion.slideSwap(stagePicture, dir) { paintStage() }
        }
        // drag the big picture sideways for the next or previous type
        stagePicture.setOnTouchListener(object : View.OnTouchListener {
            private val slop = ViewConfiguration.get(c).scaledTouchSlop
            private var x0 = 0f
            private var dragging = false
            private var velocity: VelocityTracker? = null
            private fun neighbour(dx: Float) = VehicleType.values().getOrNull(picked.ordinal + if (dx < 0) 1 else -1)
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        x0 = e.rawX; dragging = false
                        velocity?.recycle(); velocity = VelocityTracker.obtain().apply { addMovement(e) }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        velocity?.addMovement(e)
                        val dx = e.rawX - x0
                        if (!dragging && abs(dx) > slop) {
                            dragging = true
                            v.animate().cancel()
                            v.parent.requestDisallowInterceptTouchEvent(true)
                            Motion.unclip(v)
                        }
                        // at either end of the list the picture only gives a little
                        if (dragging) v.translationX = if (neighbour(dx) != null) dx else dx * 0.25f
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val vx = velocity?.run { computeCurrentVelocity(1000); xVelocity } ?: 0f
                        velocity?.recycle(); velocity = null
                        val dx = v.translationX
                        val flung = abs(vx) > 800 && vx * dx > 0
                        val next = neighbour(dx)
                        if (dragging && next != null && e.actionMasked == MotionEvent.ACTION_UP && (abs(dx) > v.width * 0.25f || flung)) choose(next)
                        else v.animate().translationX(0f).setDuration(220).setInterpolator(DecelerateInterpolator()).start()
                        dragging = false
                    }
                }
                return true
            }
        })
        val strip = HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(16), dp(4), dp(16), dp(4))
            addView(hbox(8) {
                VehicleType.values().forEach { t ->
                    val tile = vbox(4) {
                        gravity = Gravity.CENTER
                        setPadding(dp(4), dp(8), dp(4), dp(8))
                        add(vehicleImage(t, 84, 56, colour))
                        add(text(t.label, 12f, weight = Ui.Weight.MEDIUM, center = true, maxLines = 1))
                        isClickable = true; isFocusable = true
                        setOnClickListener { choose(t) }
                        Motion.pressable(this)
                    }
                    tiles[t] = tile
                    add(tile, width = 104, height = 104)
                }
            })
        }
        val colours = HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(16), dp(4), dp(16), dp(4))
            addView(hbox(12) {
                CarColour.values().forEach { col ->
                    val v = View(c).apply {
                        contentDescription = "${col.label} paint"
                        isClickable = true; isFocusable = true
                        setOnClickListener { colour = col; paint() }
                        Motion.pressable(this)
                    }
                    swatches[col] = v
                    add(v, width = 36, height = 36)
                }
            })
        }
        paint()
        strip.post { tiles[picked]?.let { strip.scrollTo((it.left - dp(16)).coerceAtLeast(0), 0) } }

        setupPage(setupHeader(a::back, step?.let { stepDots(it) }), content = {
            add(vbox(8) {
                setPadding(dp(8), 0, dp(8), 0)
                add(title("What do you drive?").apply { gravity = Gravity.CENTER_HORIZONTAL })
            })
            // the stage runs edge to edge; the picture is a share of its width (3:2), so it keeps the same room
            // either side on every phone
            val glowView = View(c).apply { background = glow() }
            add(object : FrameLayout(c) {
                override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                    val picW = (MeasureSpec.getSize(widthSpec) * STAGE_WIDTH).toInt()
                    val picH = picW * 2 / 3
                    stagePicture.layoutParams.apply { width = picW; height = picH }
                    glowView.layoutParams.height = picH + dp(48)
                    super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(picH + dp(56), MeasureSpec.EXACTLY))
                }
            }.apply {
                addView(glowView, FrameLayout.LayoutParams(-1, 0, Gravity.TOP))
                addView(stagePicture, FrameLayout.LayoutParams(0, 0, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(8) })
                addView(stageLabel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            }).also { (it.layoutParams as LinearLayout.LayoutParams).apply { leftMargin = -dp(16); rightMargin = -dp(16) } }
            // the strip runs edge to edge
            add(strip).also { (it.layoutParams as LinearLayout.LayoutParams).apply { leftMargin = -dp(16); rightMargin = -dp(16) } }
            add(text("Colour", 15f, weight = Ui.Weight.MEDIUM).apply { setPadding(dp(8), dp(16), dp(8), 0) })
            add(colours).also { (it.layoutParams as LinearLayout.LayoutParams).apply { leftMargin = -dp(16); rightMargin = -dp(16) } }
        }, actions = {
            add(button(cta) { onContinue(picked, colour) })
        })
    }

    private fun Ui.paintSwatch(v: View, colour: Int, on: Boolean) {
        v.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(colour)
            setStroke(dp(if (on) 3 else 1), color(if (on) R.color.ink else R.color.stroke))
        }
        v.contentDescription = v.contentDescription.toString().removeSuffix(", chosen") + if (on) ", chosen" else ""
    }

    private fun Ui.paintTile(v: LinearLayout, on: Boolean) {
        v.background = pressable(shape(color(R.color.surface), 20f, if (on) color(R.color.ink) else null, 2f))
        v.getChildAt(0).alpha = if (on) 1f else 0.8f
        (v.getChildAt(1) as TextView).setTextColor(color(if (on) R.color.text else R.color.muted))
        v.contentDescription = v.let { (it.getChildAt(1) as TextView).text.toString() + if (on) ", selected" else "" }
    }

    private companion object {
        /** The big picture of the choice: this share of the screen's width (3:2, like the photos). */
        const val STAGE_WIDTH = 0.88f
    }
}

// Your car (add / edit) --------------------------------------------------------------------------

/**
 * A car's details: make, model, year and the name the app shows. Saved through [ObdController.addCar]
 * or [ObdController.updateCar]; the body type is kept by [Vehicles]. The design's number plate and fuel
 * have no place in [CarDetails], so they aren't asked for.
 */
class AddCarScreen(
    a: MainActivity,
    private val mode: Mode,
    private var type: VehicleType,
    /** The paint colour picked with the type. */
    private var colour: CarColour,
    private val carId: String? = null,
    private val connectedCar: Boolean = false,
    private val returnTo: Screen? = null,
) : Screen(a) {
    enum class Mode { ONBOARDING, ADD, EDIT }

    private val car: Car? get() = carId?.let { id -> a.ctl.cars().firstOrNull { it.id == id } }
    private var make: String
    private var model: String
    private var year: String
    private var name: String
    /** In the user's fuel unit (litres or gallons), as typed; [tankAsShown] is how the saved size was shown. */
    private var tank: String
    private val tankAsShown: String
    private var error: String? = null
    /** Makes the connected car's VIN points to ("Toyota/Lexus" → Toyota, Lexus), shown first in the make picker. */
    private val vinMakes: List<String> = if (connectedCar) CarModels.named(a.ctl.connectedCarMake()) else emptyList()
    private val tankInLitres get() = a.ctl.units.volume == Units.Volume.LITRES

    init {
        val c = car
        make = c?.make ?: vinMakes.singleOrNull().orEmpty()
        model = c?.model.orEmpty()
        year = c?.year?.toString().orEmpty()
        name = c?.name.orEmpty()
        tankAsShown = c?.tankLitres?.let { Units.volume(it, a.ctl.units, decimals = 1).number.removeSuffix(".0") }.orEmpty()
        tank = tankAsShown
    }

    override fun refreshesOn(e: Ev) = false

    override fun build(): View = with(ui) {
        val editing = mode == Mode.EDIT
        val header = setupHeader(a::back, when (mode) {
            Mode.ONBOARDING -> stepDots(2)
            Mode.EDIT -> text("Your car", 15f, weight = Ui.Weight.MEDIUM)
            Mode.ADD -> null
        })
        setupPage(header, content = {
            add(hbox(12) {
                setPadding(dp(8), 0, 0, 0)
                add(intro(
                    when { editing -> car?.name ?: "Your car"; mode == Mode.ADD -> if (connectedCar) "Save this car" else "Add a car"; else -> "Your car" },
                    when { editing -> "Change how your car shows in the app."; connectedCar -> "The car you're connected to now."; else -> "So we can explain issues for your exact car." },
                ), weight = 1f)
                add(vbox(2) {
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(0, dp(4), 0, dp(8))
                    background = pressable(shape(color(R.color.surface), Ui.CARD_RADIUS))
                    add(vehicleImage(type, 105, 70, colour))
                    add(text(type.label, 12f, R.color.muted, Ui.Weight.MEDIUM, center = true, maxLines = 1))
                    contentDescription = "Vehicle type: ${type.label}. Change"
                    isClickable = true
                    setOnClickListener {
                        a.push(VehicleTypeScreen(a, type, colour, step = null, cta = "Use this") { t, c -> type = t; colour = c; a.back() })
                    }
                    Motion.pressable(this)
                }, width = 120)
            })
            add(vbox {
                background = shape(color(R.color.surface), Ui.CARD_RADIUS)
                setPadding(dp(20), dp(8), dp(20), dp(8))
                add(pickerField("Make", make, "Choose", leading = make.takeIf { it.isNotBlank() }?.let { makerTile(it) }) {
                    a.push(PickScreen(a, "Make", CarModels.makes, make, suggested = vinMakes, leading = { makerTile(it) },
                        suggestedLabel = "From your car's chassis number") { picked ->
                        if (CarModels.fold(picked) != CarModels.fold(make)) model = ""
                        make = picked
                    })
                })
                add(divider())
                add(pickerField("Model", model, if (make.isBlank()) "Choose the make first" else "Choose") {
                    if (make.isBlank()) showError("Choose the make first.")
                    else a.push(PickScreen(a, "${CarModels.known(make) ?: make.trim()} model", CarModels.models(make), model) { model = it })
                })
                add(divider())
                add(field("Year", year, "e.g. 2014", numeric = true) { year = it })
                add(divider())
                add(field(if (tankInLitres) "Fuel tank size in litres (optional)" else "Fuel tank size in gallons (optional)",
                    tank, if (tankInLitres) "e.g. 50" else "e.g. 13", decimal = true) { tank = it })
                add(divider())
                add(field("Name in the app (optional)", name, "e.g. Mum's car", last = true) { name = it })
            })
            add(text("With the tank size, the dashboard shows how far you can go on the fuel left.", 12f, R.color.muted,
                spacing = Ui.PARAGRAPH).apply { setPadding(dp(8), 0, dp(8), 0) })
            error?.let { add(text(it, 15f, R.color.red_text, spacing = Ui.PARAGRAPH).apply { setPadding(dp(8), 0, dp(8), 0) }) }
        }, actions = {
            add(button(if (editing) "Save" else "Continue") { save() })
            when (mode) {
                Mode.ONBOARDING -> add(textButton("Skip for now") { a.push(ConnectScreen(a, onboarding = true)) })
                Mode.EDIT -> add(textButton("Delete this car", R.color.red_text) { confirmDelete() })
                Mode.ADD -> {}
            }
        })
    }

    /** Looks like [field], but opens a picker instead of the keyboard. */
    private fun Ui.pickerField(label: String, value: String, hint: String, leading: View? = null, onClick: () -> Unit): View = hbox(12) {
        minimumHeight = dp(72)
        setPadding(0, dp(12), 0, dp(12))
        if (leading != null) add(leading)
        add(vbox(4) {
            add(text(label, 12f, R.color.muted))
            add(text(value.ifBlank { hint }, 20f, if (value.isBlank()) R.color.muted else R.color.text, maxLines = 1))
        }, weight = 1f)
        add(icon(R.drawable.ic_chevron, R.color.muted, 16))
        background = pressable(shape(Color.TRANSPARENT, 12f))
        contentDescription = "$label: ${value.ifBlank { "not chosen" }}. Change"
        isClickable = true; setOnClickListener { error = null; onClick() }
    }

    private fun Ui.field(label: String, value: String, hint: String, numeric: Boolean = false, decimal: Boolean = false,
                         last: Boolean = false, onChange: (String) -> Unit): View = vbox(4) {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(72)
        setPadding(0, dp(12), 0, dp(12))
        add(text(label, 12f, R.color.muted))
        add(EditText(c).apply {
            setText(value)
            this.hint = hint
            setHintTextColor(color(R.color.muted))
            setTextColor(color(R.color.text))
            textSize = 20f
            typeface = regular
            background = null
            setPadding(0, 0, 0, 0)
            setSingleLine()
            inputType = when {
                decimal -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                numeric -> InputType.TYPE_CLASS_NUMBER
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            }
            imeOptions = if (last) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT
            filters = arrayOf(InputFilter.LengthFilter(when { decimal -> 5; numeric -> 4; else -> Cars.MAX_TEXT }))
            contentDescription = label
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) { onChange(s?.toString().orEmpty()) }
            })
        })
    }

    private fun save() {
        val y = year.trim()
        if (y.isNotEmpty() && y.toIntOrNull() == null) { showError("Type the year as a number, like 2014."); return }
        val t = tank.trim().replace(',', '.')
        val tankVolume = t.toDoubleOrNull()
        if (t.isNotEmpty() && tankVolume == null) { showError("Type the tank size as a number, like ${if (tankInLitres) "50" else "13"}."); return }
        val shown = name.trim().ifEmpty { listOf(make, model).joinToString(" ") { it.trim() }.trim().ifEmpty { "My car" } }
        // untouched, the saved size stays exact (gallons shown rounded would drift it on every save)
        val tankLitres = if (tank == tankAsShown) car?.tankLitres else tankVolume?.let { Units.litres(it, a.ctl.units) }
        val details = CarDetails(shown, make, model, y.toIntOrNull(), tankLitres)
        try {
            if (mode == Mode.EDIT) {
                val id = carId ?: return
                a.ctl.updateCar(id, details)
                Vehicles.set(a, id, type)
                Vehicles.setColour(a, id, colour)
                a.back()
                return
            }
            // null = not saved; the controller has already said why (onMessage)
            val saved = a.ctl.addCar(details, connectedCar) ?: return
            Vehicles.set(a, saved.id, type)
            Vehicles.setColour(a, saved.id, colour)
            if (mode == Mode.ONBOARDING) {
                a.onboardingCarId = saved.id
                a.push(ConnectScreen(a, onboarding = true))
            } else if (returnTo != null) a.popTo(returnTo) else a.back()
        } catch (e: IllegalArgumentException) {
            showError(e.message ?: "That can't be saved.")
        }
    }

    private fun showError(s: String) { error = s; a.rerender() }

    /** Deleting asks what happens to the car's checks: deleted with it, or kept without a car. */
    private fun confirmDelete() {
        val c = car ?: return
        val checks = a.ctl.checkHistory().count { it.carId == c.id }
        a.sheet { dismiss ->
            vbox(12) {
                add(title("Delete ${c.name}?", 20f))
                val done = { deleteChecks: Boolean ->
                    dismiss()
                    a.ctl.deleteCar(c.id, deleteChecks)
                    Vehicles.forget(a, c.id)
                    if (a.openCarChoice == c.id) a.openCarChoice = null
                    a.back()
                }
                if (checks == 0) {
                    add(body("It has no saved checks.", R.color.text_secondary))
                    add(button("Delete car", Ui.Btn.DANGER) { done(false) })
                } else {
                    add(body("It has ${CarStatus.plural(checks, "saved check")}. What should happen to them?", R.color.text_secondary))
                    add(button("Keep the checks, without a car", Ui.Btn.QUIET) { done(false) })
                    add(button("Delete the car and its checks", Ui.Btn.DANGER) { done(true) })
                }
                add(textButton("Cancel") { dismiss() })
            }
        }
    }
}

// First check ------------------------------------------------------------------------------------

/** Onboarding's last step: runs the first check once connected, then sums it up. */
/**
 * A searchable list to pick one value from (a car's make or model). What's typed can be used as is,
 * so a make or model missing from the list never blocks the user.
 */
class PickScreen(
    a: MainActivity,
    private val title: String,
    private val options: List<String>,
    private val current: String,
    private val suggested: List<String> = emptyList(),
    private val suggestedLabel: String? = null,
    /** A view before each option, e.g. the make's logo; null for none. */
    private val leading: (Ui.(String) -> View)? = null,
    private val onPick: (String) -> Unit,
) : Screen(a) {
    private var query = ""

    override fun refreshesOn(e: Ev) = false

    override fun build(): View = with(ui) {
        val results = vbox(8)
        fun fill() {
            results.removeAllViews()
            val q = CarModels.fold(query)
            val typed = query.trim()
            val matches = options.filter { CarModels.fold(it).contains(q) }
            fun addNote(s: String) = results.add(note(s).apply { setPadding(dp(8), dp(4), dp(8), 0) })
            if (q.isEmpty() && suggested.isNotEmpty()) {
                suggestedLabel?.let { results.add(label(it).apply { setPadding(dp(8), dp(8), dp(8), 0) }) }
                results.add(listCard(suggested.map { optionRow(it) }))
                results.add(label("All").apply { setPadding(dp(8), dp(8), dp(8), 0) })
            }
            if (matches.isNotEmpty()) results.add(listCard(matches.map { optionRow(it) }))
            else if (options.isEmpty() && typed.isEmpty()) addNote("Type it above.")
            // what's typed, below the matches, when it isn't exactly one of the options
            if (typed.isNotEmpty() && options.none { CarModels.fold(it) == q }) {
                if (matches.isEmpty() && options.isNotEmpty()) addNote("Not in the list. You can still use what you typed.")
                results.add(listCard(listOf(row("Use \"$typed\"", leading = icon(R.drawable.ic_plus, R.color.text, 18), chevron = false) { pick(typed) })))
            }
        }
        val search = EditText(c).apply {
            setText(query)
            hint = if (options.isEmpty()) "Type it" else "Search or type"
            setHintTextColor(color(R.color.muted))
            setTextColor(color(R.color.text))
            textSize = 17f
            typeface = regular
            background = shape(color(R.color.surface), Ui.CARD_RADIUS)
            setPadding(dp(20), dp(16), dp(20), dp(16))   // single-line ignores a minimum height
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf(InputFilter.LengthFilter(Cars.MAX_TEXT))
            contentDescription = "Search $title"
            // Done uses what's typed: the one match if there's exactly one, else the text itself
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_DONE || query.isBlank()) return@setOnEditorActionListener false
                val q = CarModels.fold(query)
                pick(options.firstOrNull { CarModels.fold(it) == q } ?: options.filter { CarModels.fold(it).contains(q) }.singleOrNull() ?: query.trim())
                true
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) { query = s?.toString().orEmpty(); fill() }
            })
        }
        fill()
        // nothing to pick from: go straight to typing
        if (options.isEmpty()) search.post {
            search.requestFocus()
            c.getSystemService(InputMethodManager::class.java)?.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT)
        }
        vbox(12) {
            add(header(title, { a.back() }))
            add(page {
                add(search)
                add(results)
            })
        }
    }

    private fun Ui.optionRow(option: String): View {
        val on = CarModels.fold(option) == CarModels.fold(current)
        return row(option, trailing = if (on) "Chosen" else null, leading = leading?.invoke(this, option), chevron = false, titleWeight = if (on) Ui.Weight.MEDIUM else Ui.Weight.REGULAR) { pick(option) }
    }

    private fun pick(value: String) {
        onPick(value)
        a.back()
    }
}

class FirstCheckScreen(a: MainActivity) : Screen(a) {
    /** Whether this screen has started the check (it waits for the adapter to connect). */
    private var started = false
    /** Laid out like the check from Home, so the two look the same. */
    private val body = CheckBody(title = "Your first check is done")
    private val ticker = CheckTicker(a, this, body::showProgress)

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.SCAN, Ev.CODES, Ev.MIL, Ev.VEHICLE, Ev.ALERTS)
    override fun shownKey(): Any = listOf(a.ctl.state, started, CheckRun.phases.map(CheckRun::isDone), CheckRun.stopped,
        CarStatus.allWarnings().size, readinessText())
    override fun onLeave() { ticker.stop() }

    override fun build(): View = with(ui) {
        val state = a.ctl.state
        if (!started && state == State.CONNECTED) { started = true; a.checkCar(show = false) }
        body.started = started
        val finished = started && CheckRun.finished
        val stopped = state == State.OFFLINE || (started && CheckRun.stopped)

        val header = setupHeader(null, stepDots(4),
            if (finished) null else text("Stop check", 15f, weight = Ui.Weight.MEDIUM).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
                minHeight = dp(48); minWidth = dp(48)
                background = pressable(shape(Color.TRANSPARENT, 24f))
                isClickable = true
                setOnClickListener { a.ctl.disconnect(); a.back() }
            })
        setupPage(header, content = {
            body.addTo(this, ui, state)
            if (stopped) add(button("Try again", Ui.Btn.QUIET) { a.back() })
            // the notification question was asked at Get started; if it was turned down, one more chance here
            if (finished && !a.ctl.alertNotificationsOn()) add(alertsRow())
        }, actions = {
            if (finished) add(button(if (CarStatus.allWarnings().isEmpty()) "See my car" else "See what to do") { a.finishOnboarding() })
        }).also { body.showProgress(); ticker.restart() }
    }

    private fun Ui.alertsRow(): View = hbox(12) {
        background = shape(color(R.color.surface), Ui.CARD_RADIUS)
        setPadding(dp(20), dp(16), dp(20), dp(16))
        add(iconTile(R.drawable.ic_bell, R.color.text, color(R.color.surface2), 40, 18, 14f))
        add(vbox(2) {
            add(text("Warn me while I drive", 15f, weight = Ui.Weight.MEDIUM))
            add(text("Works with the screen off", 12f, R.color.muted))
        }, weight = 1f)
        add(button("Allow", height = 40) { a.turnOnNotifications() })
    }
}

/** Progress ring for the first check. */
/** "7 of 8 ready": the emissions self-checks done, of those the car has (null = not read yet). */
fun readinessText(): String? = Session.readiness?.second?.let { list ->
    val supported = list.filter { it.state != Readiness.State.NOT_SUPPORTED }
    "${supported.count { it.state == Readiness.State.COMPLETE }} of ${supported.size} ready"
}

/** One step of a check: a tick when done, a spinner while it runs, an empty circle while it waits. */
fun Ui.checkStep(label: String, status: String, ok: Boolean, busy: Boolean, statusColor: Int = R.color.muted): View = hbox(12) {
    minimumHeight = dp(52)
    add(when {
        ok -> FrameLayout(c).apply {
            background = shape(color(R.color.green), 10f)
            addView(icon(R.drawable.ic_check, R.color.surface, 12), FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
        }
        busy -> spinner()
        else -> View(c).apply { background = shape(Color.TRANSPARENT, 10f, color(R.color.gauge_track), 2f); layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)) }
    })
    add(text(label, 15f), weight = 1f)
    add(text(status, 12f, statusColor, Ui.Weight.MEDIUM, maxLines = 1))
    contentDescription = "$label: $status"
}

class RingView(c: Context, private val track: Int, private val fill: Int, private val stroke: Float) : View(c) {
    var progress = 0f
        set(v) { field = v; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND }
    private val oval = RectF()

    fun animateTo(from: Float, to: Float) {
        progress = to
        if (!Motion.enabled || from == to) return
        android.animation.ValueAnimator.ofFloat(from, to).apply {
            duration = 500
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { progress = it.animatedValue as Float }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val r = (min(width, height) - stroke) / 2f
        oval.set(width / 2f - r, height / 2f - r, width / 2f + r, height / 2f + r)
        paint.color = track
        canvas.drawArc(oval, 0f, 360f, false, paint)
        if (progress > 0f) { paint.color = fill; canvas.drawArc(oval, -90f, 360f * progress, false, paint) }
    }
}

// Which car today? -------------------------------------------------------------------------------

/** All saved cars as picture tiles: tap one to switch to it; Edit to change or remove them. */
class ChooseCarScreen(a: MainActivity) : Screen(a) {
    private var editing = false
    private var skipLikely = false

    override fun refreshesOn(e: Ev) = e in setOf(Ev.CARS, Ev.STATE, Ev.VEHICLE, Ev.HISTORY)

    override fun build(): View = with(ui) {
        val cars = a.ctl.cars()
        val history = a.ctl.checkHistory()
        val current = a.ctl.currentCar?.id
        val editPill = text(if (editing) "Done" else "Edit", 12f, if (editing) R.color.on_ink else R.color.text, Ui.Weight.MEDIUM, center = true).apply {
            background = pressable(shape(color(if (editing) R.color.ink else R.color.surface), 22f), onDark = editing)
            minHeight = dp(44); setPadding(dp(16), 0, dp(16), 0)
            isClickable = true; setOnClickListener { editing = !editing; a.rerender() }
        }
        setupPage(setupHeader(a::back, null, if (cars.isEmpty()) null else editPill), content = {
            add(intro(
                when { cars.isEmpty() -> "No cars yet"; editing -> "Edit your cars"; else -> "Which car today?" },
                when { cars.isEmpty() -> "Add your car to keep its checks together."; editing -> "Tap a car to change or remove it."; else -> "Pick the car you're in." },
                center = true,
            ))
            if (a.ctl.unsavedCarConnected && !editing) add(card {
                add(unsavedCarPrompt(a, skipLikely, this@ChooseCarScreen, onNo = { skipLikely = true; a.rerender() }, close = {}))
                if (cars.isNotEmpty()) add(note("Or tap the car below if it's one of yours."))
            })
            if (Session.isDemo && a.ctl.state != State.OFFLINE) add(notice("The demo car is connected. Disconnect it to choose one of your cars.", R.color.blue_text, R.color.blue_bg, R.drawable.ic_info))
            val tiles = cars.map { car -> carTile(car, carHealth(car.id, history), car.id == current) } + addTile()
            add(grid2(tiles, gap = 24).apply { setPadding(dp(8), dp(16), dp(8), 0) })
        }, actions = {
            if (cars.size >= 2) add(hbox(8) {
                gravity = Gravity.CENTER
                minimumHeight = dp(48)
                add(icon(R.drawable.ic_pin, R.color.muted, 14))
                add(text("Always open with one car? Set a default", 12f, R.color.muted))
                isClickable = true; setOnClickListener { a.push(MyCarsScreen(a)) }
            })
        })
    }

    private fun Ui.carTile(car: Car, health: Pair<String, Level>, isCurrent: Boolean): View = vbox(12) {
        gravity = Gravity.CENTER_HORIZONTAL
        add(FrameLayout(c).apply {
            background = shape(color(R.color.surface), Ui.CARD_RADIUS, if (isCurrent) color(R.color.ink) else null, 2f)
            addView(vehicleImage(Vehicles.of(a, car.id), 141, 94, Vehicles.colour(a, car.id)), FrameLayout.LayoutParams(dp(141), dp(94), Gravity.CENTER))
            addView(dot(color(CarStatus.fill(health.second))), FrameLayout.LayoutParams(dp(8), dp(8)).apply { leftMargin = dp(12); topMargin = dp(12) })
            if (editing) addView(FrameLayout(c).apply {
                background = shape(alpha(color(R.color.hero_bg), 0.45f), Ui.CARD_RADIUS)
                addView(text("Edit", 12f, weight = Ui.Weight.MEDIUM, center = true).apply {
                    background = shape(color(R.color.surface), 22f)
                }, FrameLayout.LayoutParams(dp(56), dp(44), Gravity.CENTER))
            }, FrameLayout.LayoutParams(-1, -1))
        }, height = 132)
        add(vbox(2) {
            gravity = Gravity.CENTER_HORIZONTAL
            add(hbox(6) {
                gravity = Gravity.CENTER
                makerLogo(car.make, 16)?.let { add(it) }
                add(text(car.name, 15f, weight = Ui.Weight.MEDIUM, center = true, maxLines = 1))
            })
            add(text(if (isCurrent && !editing) "Showing now" else health.first, 12f, if (isCurrent && !editing) R.color.text else CarStatus.textColor(health.second), center = true, maxLines = 1))
        })
        contentDescription = if (editing) "Edit ${car.name}" else "${car.name}. ${health.first}" + if (isCurrent) ". Showing now" else ""
        isClickable = true
        setOnClickListener {
            if (editing) a.push(AddCarScreen(a, AddCarScreen.Mode.EDIT, Vehicles.of(a, car.id), Vehicles.colour(a, car.id), carId = car.id))
            else pick(car)
        }
        Motion.pressable(this)
    }

    private fun Ui.addTile(): View = vbox(12) {
        gravity = Gravity.CENTER_HORIZONTAL
        add(FrameLayout(c).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(Ui.CARD_RADIUS).toFloat()
                setStroke(dp(2), color(R.color.btn_outline_stroke), dp(6).toFloat(), dp(5).toFloat())
            }
            addView(iconTile(R.drawable.ic_plus, R.color.text, color(R.color.surface), 48, 20, 24f), FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
        }, height = 132)
        add(vbox(2) {
            add(text("Add a car", 15f, weight = Ui.Weight.MEDIUM, center = true))
            add(text(" ", 12f, center = true))
        })
        contentDescription = "Add a car"
        isClickable = true
        setOnClickListener { startAddCar(a, this@ChooseCarScreen) }
        Motion.pressable(this)
    }

    /** Switch to [car]; while a real car is connected this says it *is* that car, which may be refused. */
    private fun pick(car: Car) {
        a.ctl.selectCar(car.id)
        // refused (another car's VIN, or the demo car): the controller has said why, so stay here
        if (a.ctl.currentCar?.id == car.id && a.isShowing(this)) a.back()
    }
}

// My cars ----------------------------------------------------------------------------------------

/** Saved cars as a list, plus which car the app opens with. */
class MyCarsScreen(a: MainActivity) : Screen(a) {
    private var skipLikely = false

    override fun refreshesOn(e: Ev) = e in setOf(Ev.CARS, Ev.STATE, Ev.VEHICLE, Ev.HISTORY)

    override fun build(): View = with(ui) {
        val cars = a.ctl.cars()
        val history = a.ctl.checkHistory()
        val choice = a.openCarChoice
        val current = a.ctl.currentCar?.id
        val addButton = FrameLayout(c).apply {
            background = pressable(shape(color(R.color.ink), 24f), onDark = true)
            addView(icon(R.drawable.ic_plus, R.color.on_ink, 18), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
            contentDescription = "Add a car"
            isClickable = true; setOnClickListener { startAddCar(a, this@MyCarsScreen) }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            Motion.pressable(this)
        }
        vbox {
            add(header("My cars", a::back, addButton))
            add(page(8) {
                setPadding(dp(16), dp(24), dp(16), 0)
                if (a.ctl.unsavedCarConnected) add(card {
                    add(unsavedCarPrompt(a, skipLikely, this@MyCarsScreen, onNo = { skipLikely = true; a.rerender() }, close = {}))
                })
                if (cars.isEmpty()) {
                    add(card {
                        add(text("No cars saved yet", 20f, weight = Ui.Weight.MEDIUM))
                        add(body("Save your car so its checks stay together. Several cars? Save each one.", R.color.text_secondary))
                        add(button("Add a car") { startAddCar(a, this@MyCarsScreen) })
                    })
                    return@page
                }
                add(listCard(cars.map { car -> carRow(car, history.firstOrNull { !it.demo && it.carId == car.id }, car.id == current) }))

                if (cars.size >= 2) {
                    add(text("When the app opens", 15f, weight = Ui.Weight.MEDIUM).apply { setPadding(dp(8), dp(24), 0, dp(4)) })
                    add(listCard(listOf(
                        radio("Open the last car I used", "Or the one you plug into", choice == null) { setChoice(null) },
                        radio("Ask me which car", "Shows all your cars to pick from", choice == MainActivity.OPEN_ASK) { setChoice(MainActivity.OPEN_ASK) },
                    ) + cars.map { car ->
                        radio("Always open ${car.name}", "Change cars from Home any time", choice == car.id) { setChoice(car.id) }
                    }))
                }
                add(note("When you plug in, the app spots which car it's in by its chassis number (VIN) and switches to it.")
                    .apply { setPadding(dp(8), dp(8), dp(8), 0) })
            })
        }
    }

    private fun setChoice(v: String?) { a.openCarChoice = v; a.rerender() }

    /** The car's picture (ticked when it's the one showing), name, year and last check; tap to switch to it, Edit to change it. */
    private fun Ui.carRow(car: Car, last: CheckRecord?, isCurrent: Boolean): View = hbox(8) {
        val sub = listOfNotNull(car.year?.toString(), last?.let {
            "last check " + (if (dayLabel(it.timeMs) == "Today") dayTimeLabel(it.timeMs) else dayLabel(it.timeMs)).replaceFirstChar { c -> c.lowercase() }
        } ?: "not checked yet").joinToString(" · ").replaceFirstChar { it.uppercase() }
        add(hbox(12) {
            minimumHeight = dp(80)
            setPadding(0, dp(12), 0, dp(12))
            add(FrameLayout(c).apply {
                addView(vehicleImage(Vehicles.of(a, car.id), 72, 48, Vehicles.colour(a, car.id)), FrameLayout.LayoutParams(dp(72), dp(48)))
                if (isCurrent) addView(FrameLayout(c).apply {
                    background = shape(color(R.color.ink), 11f, color(R.color.surface), 2f)
                    addView(icon(R.drawable.ic_check, R.color.on_ink, 12), FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER))
                }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.END or Gravity.BOTTOM))
            }, width = 76, height = 52)
            add(vbox(2) {
                add(hbox(6) {
                    gravity = Gravity.CENTER_VERTICAL
                    makerLogo(car.make, 16)?.let { add(it) }
                    add(text(car.name, 15f, weight = if (isCurrent) Ui.Weight.MEDIUM else Ui.Weight.REGULAR, maxLines = 1), weight = 1f)
                })
                add(text(sub, 12f, R.color.muted, maxLines = 2))
            }, weight = 1f)
            contentDescription = "${car.name}. $sub. " + if (isCurrent) "Showing now" else "Switch to this car"
            background = pressable(shape(Color.TRANSPARENT, Ui.CARD_RADIUS))
            isClickable = true; setOnClickListener { show(car) }
        }, weight = 1f)
        add(text("Edit", 12f, weight = Ui.Weight.MEDIUM, center = true).apply {
            background = pressable(shape(color(R.color.fill), 16f))
            gravity = Gravity.CENTER
            minHeight = dp(32); setPadding(dp(12), 0, dp(12), 0)
            contentDescription = "Edit ${car.name}"
            isClickable = true
            setOnClickListener { a.push(AddCarScreen(a, AddCarScreen.Mode.EDIT, Vehicles.of(a, car.id), Vehicles.colour(a, car.id), carId = car.id)) }
            Motion.pressable(this)
        }, height = 32)
    }

    /** Switch to [car] and show it on Home; while a real car is connected the controller may refuse (and says why). */
    private fun show(car: Car) {
        a.ctl.selectCar(car.id)
        if (a.ctl.currentCar?.id == car.id && a.isShowing(this)) a.openTab(0)
    }

    private fun Ui.radio(title: String, sub: String, on: Boolean, onClick: () -> Unit): View = hbox(12) {
        minimumHeight = dp(56)
        setPadding(0, dp(8), 0, dp(8))
        add(vbox(2) {
            add(text(title, 15f, maxLines = 2))
            add(text(sub, 12f, R.color.muted))
        }, weight = 1f)
        add(FrameLayout(c).apply {
            background = shape(Color.TRANSPARENT, 12f, color(if (on) R.color.ink else R.color.btn_outline_stroke), 2f)
            if (on) addView(View(c).apply { background = shape(color(R.color.ink), 6f) }, FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER))
        }, width = 24, height = 24)
        contentDescription = title + if (on) ", selected" else ""
        isClickable = true; setOnClickListener { onClick() }
    }
}
