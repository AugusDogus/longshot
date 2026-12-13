package dev.longshot.pixel

import dev.tear.host.Choice
import dev.tear.host.HostCtx
import dev.tear.host.Sent
import dev.tear.host.TearHostApp
import dev.tear.host.TearTest
import dev.tear.host.TestFailure
import dev.tear.host.World
import dev.tear.host.g
import dev.tear.host.json.JsonNull
import dev.tear.host.json.JsonObject
import dev.tear.host.json.JsonString
import dev.tear.host.json.JsonValue
import dev.tear.host.json.asLong
import dev.tear.host.json.jsonInt
import dev.tear.host.json.jsonObj
import dev.tear.host.json.jsonStr
import dev.tear.host.serveTests
import dev.tear.host.wire.TestInfo

/**
 * Drives the app's real [ScrollMotion] the way CaptureService does, against a page whose true
 * offset the model knows: swipes report Chrome-style offsets or native deltas, a WebView's final
 * offset can arrive late at any point around the next frame, and the user can scroll by hand
 * between frames. A frame's distance resolves as the service would, with a pixel check that
 * finds the true distance when the estimate allows it.
 *
 * The properties: a capture may stop, but a distance it joins frames at is the true one (within a
 * pixel when it falls back to children rounded on screen). And it doesn't stop when exact child
 * positions and up-to-date scroll reports agree.
 */
private const val MAX_TRAVEL = 1000
private const val PAGE = 50_000

class CaptureApp : TearHostApp {
    private val density = 2.625f
    private val motion = ScrollMotion(density)
    /** The page's true scroll offset, and where it was when the last frame was taken. */
    private var offset = 0
    private var framedAt = 0
    /**
     * A report still on its way, as (delta, offset): Chrome's final offset with no delta, or a
     * native list's spring back. It describes where the page was when the frame was taken.
     */
    private var late: Pair<Int, Int>? = null
    private var frames = 0
    /** A page is either a Chrome WebView or a native list for the whole capture; the first swipe picks. */
    private var native: Boolean? = null
    /** The service ends the capture once a distance can't be measured. */
    private var stopped = false

    init {
        frame(children = "missing")
    }

    override fun act(action: JsonValue): JsonValue {
        if (stopped) return jsonObj("stopped" to jsonInt(frames))
        val o = action as JsonObject
        o.entries["swipe"]?.let { return swipe(it as JsonObject) }
        o.entries["hand"]?.let {
            val d = (it as JsonObject).int("d")
            val start = offset
            offset = minOf(PAGE, offset + d)
            // A scroll by hand comes well after the frame, outside the window for late reports.
            if (native == true) motion.record(0, offset - start, offset, PAGE) else motion.record(-1, -1, offset, PAGE)
            return jsonObj("hand" to jsonInt(d))
        }
        throw IllegalArgumentException("unknown action $action")
    }

    private fun swipe(s: JsonObject): JsonValue {
        val d = s.int("d")
        val native = this.native ?: (s.text("kind") == "native").also { this.native = it }
        // Chrome's last report trails the page by less than the swipe, and the final one always comes.
        val lag = minOf(s.int("lag"), s.int("d") / 2)
        val start = offset
        offset = minOf(PAGE, offset + d)
        if (native) {
            // Deltas, overshooting and springing back; the spring back can be reported late.
            val rebound = s.int("rebound")
            motion.record(0, offset - start + rebound, offset + rebound, PAGE)
            if (rebound > 0) late = -rebound to offset
        } else {
            // Chrome reports offsets only, and the last one can trail the page by a few pixels.
            motion.record(-1, -1, start + (offset - start) / 2, PAGE)
            motion.record(-1, -1, offset - lag, PAGE)
            if (lag > 0) late = -1 to offset
        }
        val when_ = s.text("late")
        // Before the frame, the service is still reading the swipe: every report is motion.
        if (when_ == "before") deliverLate(asMotion = true)
        val resolved = frame(s.text("children"), when_)
        if (when_ == "after") deliverLate()
        return jsonObj("distance" to (resolved?.let { jsonInt(it) } ?: JsonNull))
    }

    /** Resolves the distance as CaptureService.shoot does, then takes the frame. */
    private fun frame(children: String, late: String = "before"): Int? {
        val truth = offset - framedAt
        val evidence: Viewport.Evidence = when (children) {
            "exact" -> Viewport.Distance(truth, 4, truth)
            "rounded" -> Viewport.Distance(truth + 1, 4, truth)
            else -> Viewport.Missing.INSTANCE
        }
        val corroborated = children == "exact" && this.late == null
        val estimate = if (frames == 0) null else motion.distance(evidence, 0, MAX_TRAVEL)
        val resolved = estimate?.let { resolve(it, truth) }
        if (frames > 0 && resolved == null) {
            if (corroborated) throw TestFailure.assertion(
                "keeps-going", "stopped although the children and scroll reports agree on $truth")
            stopped = true
            return null
        }
        motion.checkpoint()
        if (late == "measuring") deliverLate()
        motion.confirm(resolved)
        if (frames > 0 && resolved != null && resolved != truth) {
            val fallback = estimate?.fallback()
            val rounding = estimate != null && estimate.checkPixels() && fallback == resolved && Math.abs(resolved - truth) <= 1
            if (!rounding) throw TestFailure.assertion(
                "true-distance", "joined at $resolved, but the page moved $truth (estimate $estimate)")
        }
        framedAt = offset
        frames++
        return resolved
    }

    /** The pixel check: frames show the true distance, which it finds when the range allows. */
    private fun resolve(estimate: ScrollMotion.Estimate, truth: Int): Int? {
        if (!estimate.checkPixels()) return estimate.low()
        if (truth in estimate.low()..estimate.high() && estimate.high() - estimate.low() <= 20) return truth
        return estimate.fallback()
    }

    /** Handled as onAccessibilityEvent does: a late report only while measuring or ready, within the window. */
    private fun deliverLate(asMotion: Boolean = false) {
        val (dy, y) = late ?: return
        late = null
        val dx = if (dy == -1) -1 else 0
        if (asMotion || !motion.rebase(dx, dy, y, PAGE)) motion.record(dx, dy, y, PAGE)
    }

    override fun observe(): JsonValue = jsonObj("offset" to jsonInt(offset), "frames" to jsonInt(frames))
}

private fun JsonObject.int(key: String): Int = entries.getValue(key).asLong!!.toInt()
private fun JsonObject.text(key: String): String = (entries.getValue(key) as JsonString).value

class CaptureModelTest : TearTest<Unit> {
    override fun info(): TestInfo = TestInfo(
        id = "longshot-scroll-motion",
        description = "late offsets, rebounds and hand scrolls never join frames at a wrong distance",
        maxSteps = 12,
        hosts = listOf("capture"),
    )

    override fun hosts(): Map<String, (HostCtx) -> TearHostApp> = mapOf("capture" to { _ -> CaptureApp() })

    override fun state() {}

    override fun choices(w: World<Unit>): List<Choice> = listOf(
        Choice.generated("swipe", g.objectOf("swipe" to g.objectOf(
            "d" to g.int(1, 900),
            "kind" to g.oneOf(g.constant("chrome"), g.constant("native")),
            "lag" to g.oneOf(g.constant(0), g.int(1, 40)),
            "rebound" to g.oneOf(g.constant(0), g.int(1, 20)),
            "late" to g.oneOf(g.constant("before"), g.constant("measuring"), g.constant("after")),
            "children" to g.oneOf(g.constant("exact"), g.constant("rounded"), g.constant("missing")),
        )), 4),
        Choice.generated("hand", g.objectOf("hand" to g.objectOf("d" to g.int(1, 400)))),
    )

    override fun act(w: World<Unit>, action: JsonValue) {
        w.send("capture", action)
    }
}

fun main() {
    serveTests(CaptureModelTest())
}
