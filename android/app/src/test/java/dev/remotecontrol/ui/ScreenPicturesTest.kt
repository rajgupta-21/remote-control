package dev.remotecontrol.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import dev.remotecontrol.ui.theme.TextSize
import dev.remotecontrol.ui.theme.ThemePref
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.data.Appearance
import dev.remotecontrol.model.*
import dev.remotecontrol.ui.components.BottomNav
import dev.remotecontrol.ui.components.Tab
import dev.remotecontrol.ui.screens.ComputerScreen
import dev.remotecontrol.ui.screens.HomeScreen
import dev.remotecontrol.ui.screens.SessionsScreen
import dev.remotecontrol.ui.screens.SettingsScreen
import dev.remotecontrol.ui.screens.session.SessionScreen
import dev.remotecontrol.ui.theme.RcTheme
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Pictures of the main screens with a normal working day's data, to look at a layout without a phone:
 *   RC_SHOTS=/some/folder ./gradlew :app:testDebugUnitTest --tests "*ScreenPicturesTest" --rerun
 * Skipped without RC_SHOTS. It checks nothing by itself.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
open class ScreenPicturesTest {
    /** Which look the pictures are drawn in; the subclasses below draw the same screens in another one. */
    protected open val folder = ""
    protected open val theme = ThemePref.graphite
    protected open val textSize = TextSize.default

    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val dir = System.getenv("RC_SHOTS")?.let(::File)
    @Before fun onlyOnRequest() = assumeTrue("RC_SHOTS is not set", dir != null)

    private fun shot(name: String, wait: String? = null, waitTag: String? = null, before: () -> Unit = {}, content: @Composable () -> Unit) {
        rule.setContent { RcTheme(theme, textSize) { content() } }
        wait?.let { t -> rule.waitUntil(5_000) { rule.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
        waitTag?.let { t -> rule.waitUntil(5_000) { rule.onAllNodes(androidx.compose.ui.test.hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
        before()
        rule.waitForIdle()
        // captureToImage() waits for a screen refresh that never comes here, so the window draws itself into the picture.
        val view = rule.activity.window.decorView
        val bmp = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(android.graphics.Canvas(bmp)) }
        // a sheet has a window of its own, over the screen
        org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.let { d -> rule.runOnUiThread { d.draw(android.graphics.Canvas(bmp)) } }
        val to = File(dir!!, folder).apply { mkdirs() }
        File(to, "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun ago(min: Long) = java.time.Instant.now().minusSeconds(min * 60).toString()
    private fun sum(id: String, title: String, project: String, st: SessionState, min: Long, branch: String? = "main", cli: String = "claude", add: Int = 0, rem: Int = 0, files: Int = 0, pending: List<PermissionRequest> = emptyList()) =
        SessionSummary(id = id, title = title, cwd = "/home/me/projects/$project", project = project, branch = branch, cli = cli, model = "opus", askBefore = AskBefore.risky, state = st,
            createdAt = ago(min + 60), updatedAt = ago(min), added = add, removed = rem, filesChanged = files, pending = pending)
    private val ask = PermissionRequest("r1", "t1", "npm run db:reset", "execute", "npm run db:reset", listOf(PermOption("a", "Allow once", "allow_once"), PermOption("b", "Reject", "reject_once")))
    private val chat = listOf(
        Item.UserMsg("u1", "The total on the checkout page is one cent off for some carts. Find out why and fix it."),
        Item.AgentText.of("a1", "I'll look at how the total is calculated first."),
        Item.Tool("t1", "read", "Read src/cart/total.ts", "completed", listOf("src/cart/total.ts")),
        Item.Tool("t2", "search", "grep roundCents", "completed"),
        Item.Tool("t3", "edit", "Edit src/cart/total.ts", "completed", listOf("src/cart/total.ts"), 12, 4),
        Item.Tool("t4", "execute", "npm test", "completed", command = "npm test"),
        Item.AgentText.of("a2", "Fixed. Each line was rounded **before** adding, so small errors piled up. Now `total()` adds in full precision and rounds once at the end.\n\n- `src/cart/total.ts`: round once\n- `src/cart/total.test.ts`: two new cases"),
        Item.TurnSummary("s1", "end_turn", 4, 0, listOf("src/cart/total.ts", "src/cart/total.test.ts"), 31, 4, true, 0.42),
    )
    private val sessions = listOf(
        SessionUi(sum("a", "Fix checkout total rounding", "storefront", SessionState.needs_you, 2, add = 31, rem = 4, files = 2, pending = listOf(ask)), timeline = chat, pending = listOf(ask)),
        SessionUi(sum("b", "Add Stripe webhook handler", "api-gateway", SessionState.working, 1, "feat/webhooks", add = 210, rem = 38, files = 9)),
        SessionUi(sum("c", "Refactor cart store", "storefront", SessionState.done, 45, "feat/cart", add = 96, rem = 120, files = 6), timeline = chat, changes = listOf(
            ChangeFile("src/cart/total.ts", "M", 12, 4, true), ChangeFile("src/cart/total.test.ts", "A", 19, 0, true), ChangeFile("package.json", "M", 1, 1))),
        SessionUi(sum("d", "Write the release notes for 2.4", "docs", SessionState.idle, 190, cli = "kiro")),
        SessionUi(sum("e", "Upgrade to Node 22", "api-gateway", SessionState.error, 300, "chore/node-22")),
    ).associateBy { it.summary.id }
    private val machine = Machine("m", "Work laptop", "wsl",
        clis = listOf(CliInfo("claude", "Claude Code", true, "2.1.4", true), CliInfo("kiro", "kiro-cli", true, "1.9.0", true)),
        awake = AwakeStatus(true, true, "powercfg", true, "protected", lidTimeoutMin = 60),
        tunnel = TunnelStatus("https://calm-river-1832.trycloudflare.com", true),
        devServers = listOf(DevServer(port = 5173, framework = "Vite", project = "/home/me/projects/storefront")),
        stats = MachineStats(23, 61, 84, true, 190_000), nextRun = java.time.Instant.now().plusSeconds(36_000).toString(),
        features = listOf(Feature.SCHEDULES, Feature.CONTAINERS, Feature.KNOWLEDGE, Feature.LID_TIMEOUT, Feature.UPDATE, Feature.CONTEXT_METER, Feature.BOARDS, Feature.RULES, Feature.SEND_NOW, Feature.PHONES, Feature.BROWSER),
        version = DaemonVersion("0.4.0", "a1b2c3d"))
    private val usage = (6 downTo 0).map { UsageDay(java.time.LocalDate.now().minusDays(it.toLong()).toString(), costUsd = listOf(3.1, 5.4, 0.0, 7.8, 2.2, 6.3, 4.1)[6 - it], tokens = 1_200_000L, prompts = 20) }
    private val state = AppState(Conn.Online(48), machine, sessions, usage)
    private val laptop = listOf("Investigate slow CI" to "api-gateway", "Draft the onboarding guide" to "docs", "Try the new date picker" to "storefront")
        .mapIndexed { i, (t, p) -> SessionRow(savedId = "s$i", cli = "claude", title = t, project = p, updatedAt = ago(1_500L * (i + 1))) }

    @Composable private fun homeOf(s: AppState, l: List<SessionRow>) =
        HomeScreen(s, "/home/me/projects/storefront", "claude", {}, {}, {}, laptopSessions = { l }, onResume = {}, onOpenPreview = {}, onRename = {})
    @Test fun homeBusy() = shot("01-home") { homeOf(state, laptop) }
    @Test fun homeQuiet() = shot("02-home-quiet") { homeOf(state.copy(sessions = sessions.filterKeys { it == "c" || it == "d" }), laptop) }
    @Test fun homeNew() = shot("03-home-new") { homeOf(state.copy(sessions = emptyMap(), machine = machine.copy(devServers = emptyList(), nextRun = null)), emptyList()) }
    @Test fun sessionsList() = shot("04-sessions") { SessionsScreen(state, {}, {}, {}) }
    @Test fun sessionsBoard() = shot("05-sessions-board") { SessionsScreen(state, {}, {}, {}, board = true) }
    @Test fun sessionsEmpty() = shot("06-sessions-empty") { SessionsScreen(state.copy(sessions = emptyMap()), {}, {}, {}) }
    @Test fun computer() = shot("07-computer") { ComputerScreen(state, {}) }
    @Test fun settings() = shot("08-settings") { SettingsScreen(state, NotifyPrefs(), Appearance(), AskBefore.risky, {}, {}, {}, {}, {}) }
    @Test fun chatApproval() = shot("09-chat-approval") { SessionScreen(state, "a", {}) }
    @Test fun chatDone() { dev.remotecontrol.state.Store.lastTab.clear(); shot("10-chat-done") { SessionScreen(state, "c", {}) } }
    @Test fun chatEmpty() = shot("11-chat-empty") { SessionScreen(state, "d", {}) }
    @Test fun changes() { dev.remotecontrol.state.Store.lastTab["c"] = "changes"; shot("12-changes") { SessionScreen(state, "c", {}) } }

    private val shop = Event.Browser(open = true, site = "bookings.example", title = "Choose your seats", step = BrowserStep(7, "Tapped “Continue”"))
    @Composable private fun live(v: Event.Browser, w: Int = 390, h: Int = 700, field: BrowserField = BrowserField()) {
        val b = androidx.compose.runtime.remember { dev.remotecontrol.ui.screens.session.browser.FakeBrowser(dev.remotecontrol.ui.screens.session.browser.pageFrame(w, h), field,
            list = listOf(BrowserStep(1, "Opened bookings.example", 1_798_000_000_000), BrowserStep(2, "Typed in “City”", 1_798_000_009_000), BrowserStep(3, "Tapped “Continue”", 1_798_000_015_000))) }
        dev.remotecontrol.ui.screens.session.browser.BrowserScreen("a", v, null, "Claude", true, {}, source = b)
    }
    @Test fun browserWatch() = shot("30-browser-watch", waitTag = "live-picture") { live(shop) }
    @Test fun browserAsks() = shot("31-browser-asks", waitTag = "live-picture") { live(shop.copy(ask = "Log in to your account, then hand back.")) }
    @Test fun browserControl() = shot("32-browser-control", waitTag = "live-picture") { live(shop.copy(control = "you")) }
    @Test fun browserPassword() = shot("33-browser-password", waitTag = "live-picture", before = {
        rule.onNode(androidx.compose.ui.test.hasTestTag("live-picture")).performTouchInput { down(center); up() }
        rule.waitUntil(5_000) { rule.onAllNodes(androidx.compose.ui.test.hasTestTag("type-here")).fetchSemanticsNodes().isNotEmpty() }
    }) { live(shop.copy(control = "you"), field = BrowserField("secret", "Password")) }
    @Test @Config(qualifiers = "w891dp-h411dp-land-xhdpi") fun browserLandscape() = shot("34-browser-landscape", waitTag = "live-picture") { live(shop.copy(control = "you"), 1280, 620) }
    @Test @Config(qualifiers = "w891dp-h411dp-land-xhdpi") fun browserLandscapeAsks() = shot("41-browser-landscape-asks", waitTag = "live-picture") { live(shop.copy(ask = "Log in to your account, then hand back."), 1280, 620) }
    @Test fun browserWidePage() = shot("35-browser-wide-page", waitTag = "live-picture") { live(shop, 1280, 720) }
    @Test fun browserSteps() = shot("36-browser-steps", waitTag = "live-picture", before = { rule.onAllNodesWithText("Steps")[0].performClick(); rule.waitUntil(5_000) { rule.onAllNodesWithText("Opened bookings.example").fetchSemanticsNodes().isNotEmpty() } }) { live(shop) }
    @Test fun browserInChat() { dev.remotecontrol.state.Store.lastTab.clear(); shot("37-browser-chat") {
        SessionScreen(state.copy(sessions = mapOf("c" to sessions.getValue("c").copy(browser = shop, timeline = chat.take(2) + Item.Browser("b0", shop.copy(open = false, site = "old.example", why = "Nobody used it for a while.")) + Item.Browser("b1", shop) +
            Item.Browser("b2", shop.copy(site = "a-very-long-site-name.bookings.example", ask = "Log in to your account, then hand back."))))), "c", {})
    } }
    @Test fun phones() = shot("38-phones", before = { rule.waitUntil(5_000) { rule.onAllNodesWithText("Old phone").fetchSemanticsNodes().isNotEmpty() } }) {
        dev.remotecontrol.ui.screens.PhonesSheet({}, load = { listOf(PairedPhone("a", "Google Pixel 8", 1, 1, you = true, online = true), PairedPhone("b", "Old phone", 1, System.currentTimeMillis() - 200_000_000)) }, remove = {})
    }
    @Composable private fun page(wide: Boolean) = dev.remotecontrol.ui.screens.session.preview.PreviewTab("pic$wide", "Claude", machine.devServers, {}, { _, _ -> }, source = object : dev.remotecontrol.ui.screens.session.preview.PreviewSource {
        override val state = dev.remotecontrol.preview.PreviewState()
        override suspend fun open(port: Int) = PreviewInfo("p", port, "https://x.trycloudflare.com", "c")
        override suspend fun detail(previewId: String, requestId: String) = NetRecord(requestId, "GET", "/", 200)
        override suspend fun replay(previewId: String, requestId: String) = detail(previewId, requestId)
        override fun terminalLines(termId: String) = emptyList<String>()
    }, webContent = { _, _ -> androidx.compose.material3.Text("The page") }, boardCwd = "/p", wide = wide, turned = wide)
    private fun openPage() { rule.onAllNodesWithText(":5173", substring = true)[0].performClick(); rule.waitUntil(5_000) { rule.onAllNodesWithText("The page").fetchSemanticsNodes().isNotEmpty() } }
    @Test fun preview() = shot("39-preview", before = ::openPage) { dev.remotecontrol.ui.components.RcScreen(header = { dev.remotecontrol.ui.components.TopBar("Preview", onBack = {}) }) { page(false) } }
    @Test @Config(qualifiers = "w891dp-h411dp-land-xhdpi") fun previewLandscape() = shot("40-preview-landscape", before = ::openPage) { dev.remotecontrol.ui.components.RcScreen { page(true) } }

    private fun box(name: String, port: Int?, st: String = "running", project: String? = null, kind: String? = null) =
        Container(id = name, name = name, image = "$name:latest", state = st, project = project, kind = kind, createdAt = ago(3_000), ports = port?.let { listOf(ContainerPort("127.0.0.1", it, it)) }.orEmpty())
    @Test fun boards() = shot("20-boards") {
        dev.remotecontrol.ui.screens.design.DesignScreen(state, "/home/me/projects/storefront", {}, {}, boardsSource = dev.remotecontrol.ui.screens.board.FakeBoards(listOf(
            BoardSummary("b1", "Checkout flow", ago(200), frames = 3, openComments = 2), BoardSummary("b2", "New cart page", ago(4_000), frames = 1))))
    }
    @Test fun boardsEmpty() = shot("21-boards-empty") {
        dev.remotecontrol.ui.screens.design.DesignScreen(state, "/home/me/projects/storefront", {}, {}, boardsSource = dev.remotecontrol.ui.screens.board.FakeBoards())
    }
    @Test fun knowledge() = shot("22-knowledge", "notes ·") { dev.remotecontrol.ui.screens.knowledge.KnowledgeScreen(state, {}, {}, source = dev.remotecontrol.ui.screens.knowledge.FakeKnowledge()) }
    @Test fun rules() = shot("23-rules", "Every project") {
        dev.remotecontrol.ui.screens.rules.RulesScreen(state, "/home/me/projects/storefront", {}, {}, { _, _ -> }, { _, _ -> }, source = dev.remotecontrol.ui.screens.rules.FakeRules())
    }
    @Test fun schedules() = shot("24-schedules", "Nightly tests") {
        dev.remotecontrol.ui.components.RcScreen(header = { dev.remotecontrol.ui.components.TopBar("Schedules", onBack = {}) }) {
            dev.remotecontrol.ui.screens.SchedulesPane(machine.clis, {}, dev.remotecontrol.ui.screens.FakeSchedules(SchedulesReply(listOf(
                Schedule(id = "s1", name = "Nightly tests", cwd = "/home/me/projects/storefront", cli = "claude", steps = listOf(ScheduleStep("run the tests and fix failures")),
                    rule = ScheduleRule(RuleKind.TIME, cron = "0 2 * * *"), ruleText = "Every day at 02:00", nextRunAt = java.time.Instant.now().plusSeconds(36_000).toString(),
                    lastRun = ScheduleRun("r0", "s1", "Nightly tests", "time", ago(700), state = "failed"))), timeZone = "UTC")))
        }
    }
    @Test fun schedulesEmpty() = shot("25-schedules-empty") {
        dev.remotecontrol.ui.components.RcScreen(header = { dev.remotecontrol.ui.components.TopBar("Schedules", onBack = {}) }) { dev.remotecontrol.ui.screens.SchedulesPane(machine.clis, {}, dev.remotecontrol.ui.screens.FakeSchedules()) }
    }
    @Test fun containers() = shot("26-containers", "compliance-postgres") {
        dev.remotecontrol.ui.screens.containers.ContainersScreen(state, {}, {}, {}, {}, source = dev.remotecontrol.ui.screens.containers.FakeContainers(ContainerListReply(DockerState("ok", "27.3.1", compose = true),
            listOf(box("compliance-postgres", 5432, kind = "postgres"), box("storefront-web-1", 3000, project = "storefront"), box("scratch-redis", null, "exited")),
            listOf(ComposeProject("storefront", "running(1)", listOf("/home/me/projects/storefront/docker-compose.yml"), "/home/me/projects/storefront", 1, 1)))))
    }
    @Test fun files() = shot("27-files", "src") { dev.remotecontrol.ui.components.RcScreen { dev.remotecontrol.ui.screens.session.FilesTab("c", sessions.getValue("c").changes, source = dev.remotecontrol.ui.screens.session.FakeFiles) } }
    @Test fun reconnect() = shot("28-reconnect") { dev.remotecontrol.ui.screens.ReconnectScreen("Work laptop", 7_200_000, dev.remotecontrol.ui.screens.ReconnectReason.AddressGone, {}, {}) }
}

/** The same screens in the light theme. */
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class LightPicturesTest : ScreenPicturesTest() { override val folder = "light"; override val theme = ThemePref.paper }

/** The same screens on a small phone with the largest text. */
@Config(qualifiers = "w360dp-h640dp-xhdpi")
class SmallPhonePicturesTest : ScreenPicturesTest() { override val folder = "small"; override val textSize = TextSize.large }
