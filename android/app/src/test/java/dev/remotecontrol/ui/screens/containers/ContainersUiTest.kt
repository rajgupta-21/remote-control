package dev.remotecontrol.ui.screens.containers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.ComposeInfoReply
import dev.remotecontrol.model.ComposeProblem
import dev.remotecontrol.model.ComposeProject
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.Container
import dev.remotecontrol.model.ContainerInfo
import dev.remotecontrol.model.ContainerJob
import dev.remotecontrol.model.ContainerListReply
import dev.remotecontrol.model.ContainerMount
import dev.remotecontrol.model.ContainerPort
import dev.remotecontrol.model.ContainerRemoveReply
import dev.remotecontrol.model.ContainerStats
import dev.remotecontrol.model.ContainerTemplate
import dev.remotecontrol.model.DockerState
import dev.remotecontrol.model.Event
import dev.remotecontrol.model.Feature
import dev.remotecontrol.model.Machine
import dev.remotecontrol.model.PortFreeReply
import dev.remotecontrol.model.Project
import dev.remotecontrol.model.TermInfo
import dev.remotecontrol.state.CreateForm
import dev.remotecontrol.ui.components.smallPhone
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Records what the screens ask; answers from [reply]. */
class FakeContainers(var reply: ContainerListReply) : ContainersSource {
    val calls = mutableListOf<String>()
    override val jobs = MutableStateFlow<Map<String, ContainerJob>>(emptyMap())
    override val logEvents = MutableSharedFlow<Event>(extraBufferCapacity = 16)
    var info: ContainerInfo? = null
    var problems: List<ComposeProblem> = emptyList()
    override suspend fun list() = reply.also { calls += "list" }
    override suspend fun action(containerId: String, action: String) = reply.also { calls += "action $containerId $action" }
    override suspend fun inspect(containerId: String) = info ?: error("no info")
    override suspend fun reveal(containerId: String, name: String) = "s3cret".also { calls += "reveal $name" }
    override suspend fun connection(containerId: String) = "postgresql://app:x@127.0.0.1:5432/app"
    override suspend fun stats(containerId: String) = ContainerStats(1.2, 64L shl 20, 8L shl 30, 1, 2, 300L shl 20).also { calls += "stats" }
    override suspend fun shell(containerId: String, connect: Boolean) = TermInfo("t-${if (connect) "db" else "sh"}").also { calls += "shell $connect" }
    override suspend fun remove(containerId: String, confirm: String, deleteData: Boolean) = ContainerRemoveReply().also { calls += "remove $confirm $deleteData" }
    override suspend fun pull(containerId: String) = "j-pull"
    override suspend fun templates() = emptyList<ContainerTemplate>()
    override suspend fun portFree(port: Int) = PortFreeReply(true)
    override suspend fun composeFiles(cwd: String) = listOf("docker-compose.yml")
    override suspend fun create(f: CreateForm) = "j1".also { calls += "create ${f.template} ${f.name} ${f.hostPort} ${f.reachable} ${f.keepData}" }
    override suspend fun preview(f: CreateForm) = "docker run -d --name ${f.name}".also { calls += "preview" }
    override suspend fun job(jobId: String) = jobs.value[jobId] ?: ContainerJob(jobId)
    override suspend fun composeAction(project: String, action: String) = "j2".also { calls += "compose $project $action" }
    override suspend fun composeInfo(project: String) = ComposeInfoReply(reply.projects.first { it.name == project }, problems)
    override suspend fun logs(containerId: String?, project: String?) = "s1".also { calls += "logs ${containerId ?: project}" }
    override suspend fun stopLogs(streamId: String) { calls += "stop $streamId" }
    var terminal: TermInfo? = TermInfo("t-start")
    override suspend fun dockerStart() = terminal.also { calls += "dockerStart" }
    override suspend fun projects() = listOf(Project("/home/u/projects/storefront", "storefront"))
}

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class ContainersUiTest {
    @get:Rule val rule = createComposeRule()

    private fun c(name: String, state: String = "running", project: String? = null, exit: Int? = null, port: Int? = null, kind: String? = null, service: String? = null) =
        Container(id = name, name = name, image = "img:1", state = state, project = project, service = service, exitCode = exit, kind = kind, createdAt = "2026-01-01T00:00:00Z",
            ports = port?.let { listOf(ContainerPort("127.0.0.1", it, it)) }.orEmpty())

    private val ok = ContainerListReply(
        DockerState("ok", "27.3.1", compose = true),
        listOf(c("compliance-postgres", port = 5432, kind = "postgres"), c("storefront-web-1", project = "storefront", service = "web"),
            c("storefront-api-1", project = "storefront", service = "api"), c("storefront-redis-1", "restarting", project = "storefront", service = "redis"),
            c("scratch-redis", "exited", exit = 0), c("migrate-once", "exited", exit = 1)),
        listOf(ComposeProject("storefront", "running(3)", listOf("/home/u/projects/storefront/docker-compose.yml"), "/home/u/projects/storefront", 2, 3)),
    )
    private fun state(features: List<String> = listOf(Feature.CONTAINERS)) =
        AppState(conn = Conn.Online(20), machine = Machine("m1", "laptop", features = features))

    @Before fun clearCache() { ContainersCache.last.value = null }

    private fun detail(target: DetailTarget, fake: FakeContainers, st: () -> AppState = { state() }, onTerm: (String) -> Unit = {}, onAsk: (String, String) -> Unit = { _, _ -> }) =
        rule.smallPhone { DetailScreen(st(), target, onBack = {}, onOpenContainer = {}, onOpenTerminal = onTerm, onAskFix = onAsk, source = fake) }

    @Test fun listHasComposeProjectsAsRowsAndStartsAStoppedContainer() {
        val fake = FakeContainers(ok)
        var project = ""
        rule.smallPhone { ContainersScreen(state(), onBack = {}, onOpenContainer = {}, onOpenProject = { project = it }, onOpenTerminal = {}, source = fake) }
        // storefront is one row (its three services aren't repeated), next to three lone containers
        rule.onNodeWithText("All 4").assertIsDisplayed()
        rule.onNodeWithText("Running 2").assertIsDisplayed()
        rule.onNodeWithText("Docker 27.3 · 4 running").assertIsDisplayed()
        rule.onAllNodesWithText("storefront-web-1").assertCountEquals(0)
        rule.onNodeWithText("Compose · 2 running · 1 restarting").assertIsDisplayed()
        rule.onNodeWithText("storefront").performClick()
        assertEquals("storefront", project)
        rule.onNodeWithText("Stopped 2").performClick()
        rule.onAllNodesWithText("compliance-postgres").assertCountEquals(0)
        rule.onNodeWithText("Start").performClick()
        rule.waitUntil { "action scratch-redis start" in fake.calls }
    }

    @Test fun dockerNotRunningIsAnEmptyStateWithStartDocker() {
        val fake = FakeContainers(ContainerListReply(DockerState("not_running")))
        var term = ""
        rule.smallPhone { ContainersScreen(state(), onBack = {}, onOpenContainer = {}, onOpenProject = {}, onOpenTerminal = { term = it }, source = fake) }
        rule.onNodeWithText("Docker isn't running").assertIsDisplayed()
        rule.onNodeWithTag("start-docker").performClick()
        rule.waitUntil { term == "t-start" }
        assertTrue("dockerStart" in fake.calls)
    }

    @Test fun notInstalledLinksToTheInstallGuide() {
        rule.smallPhone { ContainersScreen(state(), onBack = {}, onOpenContainer = {}, onOpenProject = {}, onOpenTerminal = {}, source = FakeContainers(ContainerListReply(DockerState("not_installed")))) }
        rule.onNodeWithText("Docker isn't installed").assertIsDisplayed()
        rule.onNodeWithText("How to install Docker").assertIsDisplayed()
    }

    @Test fun withoutTheFeatureNothingIsAsked() {
        val fake = FakeContainers(ok)
        rule.smallPhone { ContainersScreen(state(features = emptyList()), onBack = {}, onOpenContainer = {}, onOpenProject = {}, onOpenTerminal = {}, source = fake) }
        rule.onNodeWithText("Update rc on this computer to manage Docker containers from here.").assertIsDisplayed()
        assertTrue(fake.calls.isEmpty())
    }

    @Test fun containerDetailHasThreeActionsAndLogsWithConnectInTheMenu() {
        val fake = FakeContainers(ok)
        fake.info = ContainerInfo("compliance-postgres", "compliance-postgres", "postgres:17", "running", kind = "postgres", ports = listOf(ContainerPort("127.0.0.1", 5432, 5432)))
        var term = ""
        detail(DetailTarget.Box("compliance-postgres"), fake, onTerm = { term = it })
        rule.waitUntil { rule.onAllNodesWithTag("act-shell").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("act-stop").assertIsDisplayed()
        rule.onNodeWithText("Restart").assertIsDisplayed()
        rule.onAllNodesWithText("Connect").assertCountEquals(0) // not on the screen: in ⋮
        rule.waitUntil { "logs compliance-postgres" in fake.calls }
        rule.onNodeWithContentDescription("More actions").performClick()
        rule.onNodeWithTag("menu-connect").performClick()
        rule.waitUntil { term == "t-db" }
    }

    @Test fun detailWithoutADatabaseHasNoConnect() {
        val fake = FakeContainers(ok)
        fake.info = ContainerInfo("web", "web", "node:22", "running")
        detail(DetailTarget.Box("web"), fake)
        rule.waitUntil { rule.onAllNodesWithTag("act-shell").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("More actions").performClick()
        rule.onAllNodesWithTag("menu-connect").assertCountEquals(0)
        rule.onNodeWithText("Pull newer image").assertIsDisplayed()
    }

    @Test fun detailsAreFoldedAndStatsAreAskedOnlyWhileOpen() {
        val fake = FakeContainers(ok)
        fake.info = ContainerInfo("web", "web", "node:22", "running")
        detail(DetailTarget.Box("web"), fake)
        rule.waitUntil { rule.onAllNodesWithTag("details-toggle").fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        assertEquals(0, fake.calls.count { it == "stats" })
        rule.onAllNodesWithTag("details").assertCountEquals(0)
        rule.onNodeWithTag("details-toggle").performClick()
        rule.waitUntil { "stats" in fake.calls }
        rule.onAllNodesWithText("node:22").assertCountEquals(2) // the header and the Image row
    }

    /** The computer stops a phone's streams when it disconnects: the logs view waits, then opens a new one on reconnect. */
    @Test fun logsStartAgainAfterAReconnect() {
        val fake = FakeContainers(ok)
        fake.info = ContainerInfo("web", "web", "node:22", "running")
        var st by androidx.compose.runtime.mutableStateOf(state().copy(conn = Conn.Connecting))
        detail(DetailTarget.Box("web"), fake, st = { st })
        rule.waitUntil { rule.onAllNodesWithText("Not connected · waiting to reconnect").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, fake.calls.count { it == "logs web" })
        rule.runOnIdle { st = state() }
        rule.waitUntil(5_000) { fake.calls.count { it == "logs web" } == 1 }
    }

    @Test fun removeIsAPlainConfirmThatSendsTheNameAndKeepsDataByDefault() {
        val fake = FakeContainers(ok)
        val info = ContainerInfo("pg", "compliance-postgres", mounts = listOf(ContainerMount("volume", "pg-data", destination = "/var/lib/postgresql/data")))
        var removed = false
        rule.smallPhone { RemoveDialog(info, fake, onDismiss = {}, onRemoved = { removed = true }) }
        rule.onNodeWithText("Remove compliance-postgres?").assertIsDisplayed()
        rule.onNodeWithTag("confirm-remove").performClick()
        rule.waitUntil { removed }
        assertEquals("remove compliance-postgres false", fake.calls.single { it.startsWith("remove") })
    }

    @Test fun removeCanAlsoDeleteTheData() {
        val fake = FakeContainers(ok)
        val info = ContainerInfo("pg", "compliance-postgres", mounts = listOf(ContainerMount("volume", "pg-data", destination = "/data")))
        var removed = false
        rule.smallPhone { RemoveDialog(info, fake, onDismiss = {}, onRemoved = { removed = true }) }
        rule.onNodeWithTag("delete-data").performClick()
        rule.onNodeWithTag("confirm-remove").performClick()
        rule.waitUntil { removed }
        assertEquals("remove compliance-postgres true", fake.calls.single { it.startsWith("remove") })
    }

    @Test fun projectDetailShowsServicesActionsAndTheFixItCard() {
        val fake = FakeContainers(ok)
        fake.problems = listOf(ComposeProblem("redis", "storefront-redis-1", "restarting", 3, 1, listOf("Fatal error: can't open config file")))
        var asked: Pair<String, String>? = null
        detail(DetailTarget.Project("storefront"), fake, onAsk = { cwd, p -> asked = cwd to p })
        rule.waitUntil { rule.onAllNodesWithTag("services").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("redis").assertExists() // services by name
        rule.onNodeWithTag("compose-up").performClick()
        rule.waitUntil { "compose storefront up" in fake.calls }
        rule.waitUntil { rule.onAllNodesWithTag("ask-fix").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("ask-fix").performClick()
        assertEquals("/home/u/projects/storefront", asked?.first)
        assertTrue(asked!!.second.contains("Fatal error: can't open config file"))
        rule.waitUntil { "logs storefront" in fake.calls }
    }

    @Test fun newContainerNeedsOnlyTemplateNameAndPort() {
        val fake = FakeContainers(ok)
        var job = ""
        rule.smallPhone { NewContainerSheet(fake, "/home/u/projects/storefront", onDismiss = {}, onStarted = { job = it }) }
        rule.onNodeWithTag("tpl-redis").performClick()
        // the rest is folded away with safe defaults, and the dry run isn't asked until it shows
        rule.onAllNodesWithText("Keep data").assertCountEquals(0)
        rule.onNodeWithText("keeps data · this computer only · storefront").assertIsDisplayed()
        rule.onNodeWithTag("start-container").performClick()
        rule.waitUntil { job == "j1" }
        assertEquals("create redis storefront-redis 6379 false true", fake.calls.single { it.startsWith("create") })
        assertEquals(0, fake.calls.count { it == "preview" })
    }

    @Test fun moreOptionsShowTheDefaultsAndTheCommand() {
        val fake = FakeContainers(ok)
        rule.smallPhone { NewContainerSheet(fake, "/home/u/projects/storefront", onDismiss = {}, onStarted = {}) }
        rule.onNodeWithTag("more-options").performClick()
        rule.onNodeWithText("Off: only this computer can connect").assertExists()
        rule.onNodeWithText("Keep data").assertExists()
        rule.waitUntil(3_000) { "preview" in fake.calls }
    }
}
