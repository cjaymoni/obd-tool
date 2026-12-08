package com.obdreader.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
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
 * short (the host's scroll view fills the window), or after the content when it's long.
 */
fun Ui.setupPage(header: View?, content: LinearLayout.() -> Unit, actions: LinearLayout.() -> Unit = {}): View = vbox {
    if (header != null) add(header)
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

/** A vehicle picture at a fixed size. */
/** A body type's picture; painted when [colour] is given (a saved car's colour, or the one being picked). */
fun Ui.vehicleImage(type: VehicleType, w: Int, h: Int, colour: Int? = null): ImageView = ImageView(c).apply {
    if (colour != null) setImageDrawable(CarPaint.drawable(c, type.picture, type.paint, colour)) else setImageResource(type.picture)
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

/** "Toyota Corolla · 2014", or null when nothing was filled in. */
fun carDetail(car: Car): String? = listOfNotNull(
    listOfNotNull(car.make, car.model).filter { !car.name.contains(it, ignoreCase = true) }.joinToString(" ").ifEmpty { null },
    car.year?.toString()?.takeIf { it !in car.name },
).joinToString(" · ").ifEmpty { null }

/** How a saved car looked at its last check: a short status and its level (for the dot and text colour). */
fun carHealth(carId: String, history: List<CheckRecord>): Pair<String, Level> {
    val last = history.firstOrNull { !it.demo && it.carId == carId } ?: return "Not checked yet" to Level.UNKNOWN
    val n = last.codes.size
    val stored = last.dtcs.any { it.kind == Dtc.Kind.STORED } || last.milOn == true
    return when {
        n == 0 && last.milOn == true -> "Warning light on" to Level.CRITICAL
        n == 0 -> "All good" to Level.GOOD
        stored -> CarStatus.plural(n, "warning") to Level.CRITICAL
        else -> CarStatus.plural(n, "warning") to Level.ATTENTION
    }
}

/** Status line with a coloured dot (red / amber / green / grey keep their fixed meanings). */
fun Ui.statusLine(s: String, level: Level, medium: Boolean = true): View = hbox(6) {
    add(dot(color(CarStatus.fill(level)), 6))
    add(text(s, 12f, CarStatus.textColor(level), if (medium) Ui.Weight.MEDIUM else Ui.Weight.REGULAR, maxLines = 1))
}

/** Starts "add a car": pick its type, then its details; afterwards the app comes back to [returnTo]. */
fun startAddCar(a: MainActivity, returnTo: Screen?, connectedCar: Boolean = false) =
    a.push(VehicleTypeScreen(a, VehicleType.DEFAULT, null, step = null, cta = "Continue") { t, colour ->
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

class WelcomeScreen(a: MainActivity) : Screen(a) {
    override fun refreshesOn(e: Ev) = false

    override fun build(): View = with(ui) {
        setupPage(null, content = {
            setPadding(0, dp(24), 0, 0)
            // the car with two sample readings floating around it
            add(FrameLayout(c).apply {
                addView(View(c).apply { background = glow() }, FrameLayout.LayoutParams(-1, dp(300), Gravity.CENTER))
                addView(vehicleImage(VehicleType.SUV, 252, 168), FrameLayout.LayoutParams(dp(252), dp(168), Gravity.CENTER))
                addView(sampleChip("Battery 12.6 V", Level.GOOD), FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { leftMargin = dp(24) })
                addView(sampleChip("1 warning to look at", Level.ATTENTION), FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { rightMargin = dp(24) })
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }, height = 260)
            add(vbox(24) {
                setPadding(dp(24), dp(16), dp(24), 0)
                add(intro("Know what your car is telling you",
                    "Plug a small adapter into your car. We turn its warnings into plain words and tell you what to do."))
                add(vbox(12) {
                    add(point(R.drawable.ic_warning, "Warning lights explained"))
                    add(point(R.drawable.ic_bell, "Alerts while you drive"))
                    add(point(R.drawable.ic_clock, "A history to show your mechanic"))
                })
            })
        }, actions = {
            add(button("Get started") {
                a.push(VehicleTypeScreen(a, VehicleType.DEFAULT, null, step = 1, cta = "Continue") { t, colour ->
                    a.push(AddCarScreen(a, AddCarScreen.Mode.ONBOARDING, t, colour))
                })
            })
        })
    }

    private fun Ui.sampleChip(s: String, level: Level): View = hbox(6) {
        background = shape(color(R.color.surface), 16f)
        minimumHeight = dp(32)
        setPadding(dp(12), 0, dp(12), 0)
        add(dot(color(CarStatus.fill(level)), 6))
        add(text(s, 12f, CarStatus.textColor(level), Ui.Weight.MEDIUM))
    }

    private fun Ui.point(iconRes: Int, s: String): View = hbox(12) {
        add(FrameLayout(c).apply {
            background = shape(color(R.color.surface), 16f)
            addView(icon(iconRes, R.color.text, 16), FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER))
        }, width = 32, height = 32)
        add(text(s, 15f), weight = 1f)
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
    initialColour: Int?,
    private val step: Int?,
    private val cta: String,
    private val onContinue: (VehicleType, Int) -> Unit,
) : Screen(a) {
    private var picked = initial
    private var colour = initialColour ?: CarPaint.WHITE
    override fun refreshesOn(e: Ev) = false

    override fun build(): View = with(ui) {
        val stagePicture = vehicleImage(picked, 300, 200, colour)
        val stageLabel = text(picked.label, 20f, weight = Ui.Weight.MEDIUM, center = true)
        val bikeNote = note("Most motorbikes need a special cable to connect.", R.color.amber_text).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = if (picked == VehicleType.MOTORBIKE) View.VISIBLE else View.GONE
        }
        val tiles = mutableMapOf<VehicleType, LinearLayout>()
        val swatches = mutableMapOf<Int, View>()
        fun paintStage() {
            stagePicture.setImageDrawable(CarPaint.drawable(c, picked.picture, picked.paint, colour))
            stageLabel.text = picked.label
        }
        fun paintTiles() {
            bikeNote.visibility = if (picked == VehicleType.MOTORBIKE) View.VISIBLE else View.GONE
            tiles.forEach { (t, v) ->
                paintTile(v, t == picked)
                (v.getChildAt(0) as ImageView).setImageDrawable(CarPaint.drawable(c, t.picture, t.paint, colour))
            }
            swatches.forEach { (col, v) -> paintSwatch(v, col, col == colour) }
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
                CarPaint.SWATCHES.forEach { (name, col) ->
                    val v = View(c).apply {
                        contentDescription = "$name paint"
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
                add(title("What do you drive?"))
                add(body("It shows on your home screen.", R.color.text_secondary))
            })
            add(FrameLayout(c).apply {
                addView(View(c).apply { background = glow() }, FrameLayout.LayoutParams(-1, dp(240), Gravity.TOP))
                addView(stagePicture, FrameLayout.LayoutParams(dp(300), dp(200), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(8) })
                addView(stageLabel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            }, height = 256)
            add(bikeNote)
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
    /** The paint colour picked with the type (null = not picked). */
    private var colour: Int?,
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
                    when { editing -> "Change how your car shows in the app."; connectedCar -> "The car you're connected to now."; else -> "So the app knows which car it's looking at." },
                ), weight = 1f)
                add(vbox(2) {
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(0, dp(4), 0, dp(8))
                    background = pressable(shape(color(R.color.surface), 20f))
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
                background = shape(color(R.color.surface), 28f)
                setPadding(dp(20), dp(8), dp(20), dp(8))
                add(pickerField("Make", make, "Choose") {
                    a.push(PickScreen(a, "Make", CarModels.makes, make, suggested = vinMakes,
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
    private fun Ui.pickerField(label: String, value: String, hint: String, onClick: () -> Unit): View = hbox(12) {
        minimumHeight = dp(72)
        setPadding(0, dp(12), 0, dp(12))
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
            background = shape(color(R.color.surface), 20f)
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
        return row(option, trailing = if (on) "Chosen" else null, chevron = false, titleWeight = if (on) Ui.Weight.MEDIUM else Ui.Weight.REGULAR) { pick(option) }
    }

    private fun pick(value: String) {
        onPick(value)
        a.back()
    }
}

class FirstCheckScreen(a: MainActivity) : Screen(a) {
    private var startedAt = 0L
    private var lastProgress = 0f

    override fun refreshesOn(e: Ev) = e in setOf(Ev.STATE, Ev.SCAN, Ev.CODES, Ev.MIL, Ev.VEHICLE, Ev.ALERTS)
    override fun onLiveValue(pid: Pid, value: Double?, extra: String?) { if (!done()) redrawNowAndThen(1_500) }

    private fun warningsDone() = CarStatus.scanned && !a.scanning
    private fun readingsDone() = CarStatus.batteryVolts() != null && CarStatus.coolant() != null
    private fun emissionsDone() = Session.readiness != null
    /** Waits for every reading, but never longer than [WAIT_MS] once the codes are in. */
    private fun done() = warningsDone() && ((readingsDone() && emissionsDone()) || since() > WAIT_MS)
    private fun since() = android.os.SystemClock.uptimeMillis() - startedAt

    override fun build(): View = with(ui) {
        val state = a.ctl.state
        if (startedAt == 0L && state == State.CONNECTED) {
            startedAt = android.os.SystemClock.uptimeMillis()
            a.checkCar()
            // make sure the summary shows even if a reading never arrives
            a.window.decorView.postDelayed({ if (a.isShowing(this@FirstCheckScreen)) a.rerender() }, WAIT_MS + 200)
        }
        val finished = done()
        val steps = listOf(state == State.CONNECTED, warningsDone(), readingsDone() || finished, emissionsDone() || finished)
        val progress = if (finished) 1f else steps.count { it } / steps.size.toFloat()
        val level = CarStatus.overall()

        val header = setupHeader(null, stepDots(4),
            if (finished) null else text("Cancel", 12f, weight = Ui.Weight.MEDIUM).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
                minHeight = dp(44); minWidth = dp(44)
                isClickable = true
                setOnClickListener { a.ctl.disconnect(); a.back() }
            })
        setupPage(header, content = {
            add(FrameLayout(c).apply {
                val ring = RingView(c, color(R.color.gauge_track), color(if (finished) CarStatus.fill(level) else R.color.ink), dp(10).toFloat())
                addView(ring, FrameLayout.LayoutParams(dp(200), dp(200), Gravity.CENTER))
                ring.animateTo(lastProgress, progress); lastProgress = progress
                addView(vbox(4) {
                    gravity = Gravity.CENTER
                    add(text(if (finished) CarStatus.issueCount.toString() else "${(progress * 100).toInt()}%", 56f, center = true).apply { letterSpacing = -0.04f })
                    add(text(if (finished) (if (CarStatus.issueCount == 1) "warning found" else "warnings found") else "About 30 seconds", 12f, R.color.muted, center = true))
                }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            }, height = 200)
            add(vbox(8) {
                setPadding(dp(8), dp(12), dp(8), 0)
                add(text(if (finished) "Your first check is done" else "Checking your car", 20f, weight = Ui.Weight.MEDIUM, center = true))
                add(body(lede(finished, state, level), R.color.text_secondary).apply { gravity = Gravity.CENTER_HORIZONTAL })
            })
            if (!finished) {
                add(listCard(listOf(
                    stepRow("Connected to adapter", if (state == State.CONNECTED) "Done" else if (state == State.CONNECTING) "Connecting…" else "Not connected", steps[0], state == State.CONNECTING),
                    stepRow("Looking for warnings", if (warningsDone()) (if (CarStatus.issueCount == 0) "None" else "${CarStatus.issueCount} found") else "Reading…", steps[1], a.scanning || (steps[0] && !steps[1])),
                    stepRow("Battery and temperature", if (steps[2]) "Done" else "Reading…", steps[2], steps[0] && !steps[2]),
                    stepRow("Emissions test", readinessText() ?: if (warningsDone()) "Reading…" else "Next", steps[3], warningsDone() && !steps[3]),
                )))
                add(note("We only read from your car. Nothing gets changed.").apply { gravity = Gravity.CENTER_HORIZONTAL })
                if (state == State.OFFLINE) add(button("Try again", Ui.Btn.QUIET) { a.back() })
            } else {
                add(hbox(8, center = false) {
                    add(summaryTile("Warnings", CarStatus.issueCount.toString(), if (CarStatus.issueCount == 0) Level.GOOD else level), weight = 1f, height = -1)
                    val v = CarStatus.batteryVolts()
                    add(summaryTile("Battery", v?.let { "%.1f V".format(it) } ?: "—", CarStatus.batteryLevel(v)), weight = 1f, height = -1)
                    val t = CarStatus.coolant()
                    add(summaryTile("Temp", Units.temperature(t).text, CarStatus.coolantLevel(t)), weight = 1f, height = -1)
                })
                add(alertsRow())
            }
        }, actions = {
            if (finished) add(button("See my car") { a.finishOnboarding() })
        })
    }

    private fun lede(finished: Boolean, state: State, level: Level): String = when {
        !finished && state == State.OFFLINE -> "Lost the adapter. Check it's plugged in, then try again."
        !finished -> "Keep the adapter plugged in."
        level == Level.GOOD -> "Nothing to worry about right now."
        level == Level.ATTENTION -> "Nothing urgent. ${CarStatus.plural(CarStatus.issueCount, "thing")} to look at soon."
        level == Level.CRITICAL -> "Something needs attention soon. Home shows what to do."
        else -> "Your car didn't answer everything. You can check again from Home."
    }

    private fun readinessText(): String? = Session.readiness?.second?.let { list ->
        val supported = list.filter { it.state != Readiness.State.NOT_SUPPORTED }
        "${supported.count { it.state == Readiness.State.COMPLETE }} of ${supported.size} ready"
    }

    private fun Ui.stepRow(label: String, status: String, ok: Boolean, busy: Boolean): View = hbox(12) {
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
        add(text(status, 12f, R.color.muted, maxLines = 1))
        contentDescription = "$label: $status"
    }

    private fun Ui.summaryTile(label: String, value: String, level: Level): View = vbox(4) {
        background = shape(color(R.color.surface), 20f)
        setPadding(dp(12), dp(16), dp(12), dp(16))
        add(hbox(6) { add(dot(color(CarStatus.fill(level)), 6)); add(text(label, 12f, R.color.muted, maxLines = 1)) })
        add(text(value, 20f, maxLines = 1).apply { letterSpacing = -0.02f })
    }

    private fun Ui.alertsRow(): View = hbox(12) {
        background = shape(color(R.color.surface), 24f)
        setPadding(dp(20), dp(16), dp(20), dp(16))
        add(iconTile(R.drawable.ic_bell, R.color.text, color(R.color.surface2), 40, 18, 14f))
        add(vbox(2) {
            add(text("Warn me while I drive", 15f, weight = Ui.Weight.MEDIUM))
            add(text("Works with the screen off", 12f, R.color.muted))
        }, weight = 1f)
        if (a.ctl.alertNotificationsOn()) add(chip("On", R.color.green_text, R.color.green_bg))
        else add(button("Allow", height = 40) { a.turnOnNotifications() })
    }

    private companion object { const val WAIT_MS = 20_000L }
}

/** Progress ring for the first check. */
private class RingView(c: Context, private val track: Int, private val fill: Int, private val stroke: Float) : View(c) {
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
            background = shape(color(R.color.surface), 28f, if (isCurrent) color(R.color.ink) else null, 2f)
            addView(vehicleImage(Vehicles.of(a, car.id), 141, 94, Vehicles.colour(a, car.id)), FrameLayout.LayoutParams(dp(141), dp(94), Gravity.CENTER))
            addView(dot(color(CarStatus.fill(health.second))), FrameLayout.LayoutParams(dp(8), dp(8)).apply { leftMargin = dp(12); topMargin = dp(12) })
            if (editing) addView(FrameLayout(c).apply {
                background = shape(alpha(color(R.color.hero_bg), 0.45f), 28f)
                addView(text("Edit", 12f, weight = Ui.Weight.MEDIUM, center = true).apply {
                    background = shape(color(R.color.surface), 22f)
                }, FrameLayout.LayoutParams(dp(56), dp(44), Gravity.CENTER))
            }, FrameLayout.LayoutParams(-1, -1))
        }, height = 132)
        add(vbox(2) {
            gravity = Gravity.CENTER_HORIZONTAL
            add(text(car.name, 15f, weight = Ui.Weight.MEDIUM, center = true, maxLines = 1))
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
                cornerRadius = dp(28).toFloat()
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
        val addButton = FrameLayout(c).apply {
            background = pressable(shape(color(R.color.ink), 22f), onDark = true)
            addView(icon(R.drawable.ic_plus, R.color.on_ink, 18), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
            contentDescription = "Add a car"
            isClickable = true; setOnClickListener { startAddCar(a, this@MyCarsScreen) }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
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
                cars.forEach { car -> add(carRow(car, carHealth(car.id, history), isDefault = choice == car.id)) }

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

    private fun Ui.carRow(car: Car, health: Pair<String, Level>, isDefault: Boolean): View = hbox(12) {
        background = pressable(shape(color(R.color.surface), 24f))
        minimumHeight = dp(88)
        setPadding(dp(8), dp(8), dp(16), dp(8))
        add(FrameLayout(c).apply {
            background = shape(color(R.color.surface2), 18f)
            addView(vehicleImage(Vehicles.of(a, car.id), 84, 56, Vehicles.colour(a, car.id)), FrameLayout.LayoutParams(dp(84), dp(56), Gravity.CENTER))
        }, width = 96, height = 72)
        add(vbox(4) {
            add(hbox(8) {
                add(text(car.name, 15f, weight = Ui.Weight.MEDIUM, maxLines = 1), weight = if (isDefault) 0f else 1f)
                if (isDefault) add(text("Default", 12f, R.color.on_ink, Ui.Weight.MEDIUM).apply {
                    background = shape(color(R.color.ink), 10f); setPadding(dp(8), dp(2), dp(8), dp(2))
                })
            })
            add(text(carDetail(car) ?: "No details yet", 12f, R.color.muted, maxLines = 1))
            add(statusLine(health.first, health.second))
        }, weight = 1f)
        add(icon(R.drawable.ic_chevron, R.color.muted, 14))
        contentDescription = "${car.name}. ${carDetail(car) ?: ""}. ${health.first}" + if (isDefault) ". Default" else ""
        isClickable = true
        setOnClickListener { a.push(AddCarScreen(a, AddCarScreen.Mode.EDIT, Vehicles.of(a, car.id), Vehicles.colour(a, car.id), carId = car.id)) }
        Motion.pressable(this)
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
