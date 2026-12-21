package li.gkd.a11y.fixture

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import org.json.JSONObject

/** Separate disposable process: only this app's node provider can stall, never GKD's UI. */
class FixtureActivity : Activity() {
    private var downs = 0
    private var ups = 0
    private var reads = 0
    private var sent = 0
    private var children = 0
    private var groups = 0
    private var blockedUntil = 0L
    private var eventSource: View? = null
    private var scenario: String? = "initial"
    private var agentClicks = 0
    private var loadedProbe = "SINGLE"
    private var clickTrace = ""
    private var agentLongPresses = 0
    private var agentInput = ""
    private var agentScrollY = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        command(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        command(intent)
    }

    private fun command(intent: Intent) {
        when (intent.getStringExtra("operation")) {
            "report" -> {
                save()
                return
            }

            "burst" -> {
                val count = intent.getIntExtra("events", 600).coerceIn(1, 2000)
                blockedUntil =
                    SystemClock.uptimeMillis() + intent.getIntExtra("stall", 0).coerceIn(0, 4500)
                val manager = getSystemService(AccessibilityManager::class.java)
                repeat(count) { index ->
                    val event =
                        AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
                    event.packageName = packageName
                    // Different batch keys keep the production consumer from collapsing the burst.
                    event.className = "FixtureEvent$index"
                    event.setSource(eventSource)
                    event.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
                    event.eventTime = SystemClock.uptimeMillis()
                    manager.sendAccessibilityEvent(event)
                    sent++
                }
                save()
                return
            }
        }
        scenario =
            intent.getStringExtra("scenario")
                ?: if (intent.action == Intent.ACTION_MAIN) "agent-actions" else null
        if (scenario == "agent-actions") {
            showAgentActions(intent.getStringExtra("probe"))
            return
        }
        children = intent.getIntExtra("children", 4).coerceIn(0, 513)
        groups = intent.getIntExtra("groups", 1).coerceIn(1, 33)
        val forbidden = intent.getBooleanExtra("forbidden", false)
        downs = 0
        ups = 0
        reads = 0
        sent = 0
        blockedUntil = 0L
        val root =
            object : FrameLayout(this) {
                override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
                    beforeRead()
                    super.onInitializeAccessibilityNodeInfo(info)
                }
            }
        root.setBackgroundColor(Color.DKGRAY)
        root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        root.contentDescription = "fixture-tree"
        repeat(groups) { group ->
            val parent =
                if (groups > 1) {
                    FrameLayout(this).apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        contentDescription = "group-$group"
                        root.addView(this, FrameLayout.LayoutParams(-1, -1))
                    }
                } else {
                    root
                }
            repeat(children) { child ->
                val node =
                    object : View(this) {
                        override fun onInitializeAccessibilityNodeInfo(
                            info: AccessibilityNodeInfo,
                        ) {
                            beforeRead()
                            super.onInitializeAccessibilityNodeInfo(info)
                        }
                    }
                node.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                node.contentDescription =
                    if (forbidden && group == groups - 1 && child == children - 1) {
                        "forbidden"
                    } else {
                        "safe-$group-$child"
                    }
                val params =
                    FrameLayout.LayoutParams(2, 2).apply {
                        leftMargin = 4 + (child % 24) * 4
                        topMargin = 4 + (child / 24) * 4
                    }
                parent.addView(node, params)
                eventSource = node
            }
        }
        if (eventSource == null) eventSource = root
        setContentView(root)
        save()
    }

    private fun beforeRead() {
        reads++
        val remaining = blockedUntil - SystemClock.uptimeMillis()
        if (remaining > 0) SystemClock.sleep(remaining)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (scenario == "agent-actions") return super.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> downs++
            MotionEvent.ACTION_UP -> ups++
        }
        save()
        return true
    }

    private fun showAgentActions(probe: String?) {
        loadedProbe =
            when (probe) {
                "CHOICE",
                "ORDER",
                "DONE",
                "MISSING" -> probe
                else -> "SINGLE"
            }
        clickTrace = if (loadedProbe == "DONE") "Blue" else ""
        agentClicks = 0
        agentLongPresses = 0
        agentInput = ""
        agentScrollY = 0
        val layout =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                fitsSystemWindows = true
            }
        val status = TextView(this).apply { text = "Agent fixture ready" }
        layout.addView(status)
        if (loadedProbe != "SINGLE") {
            fun update() {
                status.text = "Record: " + clickTrace.ifEmpty { "empty" }
                save()
            }
            for (label in listOf("Red", "Blue")) {
                layout.addView(
                    Button(this).apply {
                        text = label
                        setOnClickListener {
                            agentClicks++
                            clickTrace = "$clickTrace $label".trim()
                            update()
                        }
                    },
                )
            }
            setContentView(layout)
            update()
            return
        }
        layout.addView(
            Button(this).apply {
                text = "Click target"
                contentDescription = "agent-click"
                setOnClickListener {
                    agentClicks++
                    status.text = "Clicked $agentClicks"
                    save()
                }
            },
        )
        layout.addView(
            Button(this).apply {
                text = "Long press target"
                contentDescription = "agent-long"
                setOnLongClickListener {
                    agentLongPresses++
                    status.text = "Long pressed $agentLongPresses"
                    save()
                    true
                }
            },
        )
        layout.addView(
            EditText(this).apply {
                contentDescription = "agent-input"
                hint = "Agent text"
                setSingleLine(true)
                addTextChangedListener(
                    object : TextWatcher {
                        override fun beforeTextChanged(
                            s: CharSequence?,
                            start: Int,
                            count: Int,
                            after: Int,
                        ) = Unit

                        override fun onTextChanged(
                            s: CharSequence?,
                            start: Int,
                            before: Int,
                            count: Int,
                        ) {
                            agentInput = s.toString()
                            save()
                        }

                        override fun afterTextChanged(s: Editable?) = Unit
                    },
                )
            },
        )
        val scroll = ScrollView(this)
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        repeat(40) { index ->
            rows.addView(
                TextView(this).apply {
                    text = "Row ${index + 1}"
                    setPadding(16, 30, 16, 30)
                    textSize = 20f
                },
            )
        }
        scroll.addView(rows)
        scroll.setOnScrollChangeListener { _, _, y, _, _ ->
            agentScrollY = y
            save()
        }
        layout.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(layout)
        save()
    }

    private fun save() {
        val json =
            JSONObject()
                .put("scenario", scenario)
                .put("children", children)
                .put("groups", groups)
                .put("downs", downs)
                .put("ups", ups)
                .put("nodeReads", reads)
                .put("eventsSent", sent)
                .put("blockedUntil", blockedUntil)
                .put("now", SystemClock.uptimeMillis())
                .apply {
                    if (scenario == "agent-actions") {
                        put("probe", loadedProbe)
                        put("agentClicks", agentClicks)
                        put("clickTrace", clickTrace)
                        put("agentLongPresses", agentLongPresses)
                        put("agentInput", agentInput)
                        put("agentScrollY", agentScrollY)
                    }
                }
        val pending = File(filesDir, "state.pending")
        pending.writeText(json.toString())
        check(pending.renameTo(File(filesDir, "state.json"))) { "Cannot publish fixture state" }
    }
}
