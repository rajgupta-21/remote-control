package dev.remotecontrol.ui.screens.containers

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.ComposeInfoReply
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
    override suspend fun list() = reply.also { calls += "list" }
    override suspend fun action(containerId: String, action: String) = reply.also { calls += "action $containerId $action" }
    override suspend fun inspect(containerId: String) = info ?: error("no info")
    override suspend fun reveal(containerId: String, name: String) = "s3cret".also { calls += "reveal $name" }
    override suspend fun connection(containerId: String) = "postgresql://app:x@127.0.0.1:5432/app"
    override suspend fun stats(containerId: String) = ContainerStats(1.2, 64L shl 20, 8L shl 30, 1, 2, 300L shl 20)
    override suspend fun shell(containerId: String, connect: Boolean) = TermInfo("t-${if (connect) "db" else "sh"}").also { calls += "shell $connect" }
    override suspend fun remove(containerId: String, confirm: String, deleteData: Boolean) = ContainerRemoveReply().also { calls += "remove $confirm $deleteData" }
    override suspend fun pull(containerId: String) = "j-pull"
    override suspend fun templates() = emptyList<ContainerTemplate>()
    override suspend fun portFree(port: Int) = PortFreeReply(true)
    override suspend fun composeFiles(cwd: String) = listOf("docker-compose.yml")
    override suspend fun create(f: CreateForm) = "j1".also { calls += "create ${f.template} ${f.name} ${f.hostPort} ${f.reachable}" }
    override suspend fun preview(f: CreateForm) = "docker run -d --name ${f.name}"
    override suspend fun job(jobId: String) = jobs.value[jobId] ?: ContainerJob(jobId)
    override suspend fun composeAction(project: String, action: String) = "j2".also { calls += "compose $project $action" }
    override suspend fun composeInfo(project: String) = ComposeInfoReply(reply.projects.first { it.name == project })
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

    private fun c(name: String, state: String = "running", project: String? = null, exit: Int? = null, port: Int? = null, kind: String? = null) =
        Container(id = name, name = name, image = "img:1", state = state, project = project, exitCode = exit, kind = kind, createdAt = "2026-01-01T00:00:00Z",
            ports = port?.let { listOf(ContainerPort("127.0.0.1", it, it)) }.orEmpty())

    private val ok = ContainerListReply(
        DockerState("ok", "27.3.1", compose = true),
        listOf(c("compliance-postgres", port = 5432, kind = "postgres"), c("web", project = "storefront"), c("api", project = "storefront"),
            c("redis", "restarting", project = "storefront"), c("scratch-redis", "exited", exit = 0), c("migrate-once", "exited", exit = 1)),
        listOf(ComposeProject("storefront", "running(3)", listOf("/home/u/projects/storefront/docker-compose.yml"), "/home/u/projects/storefront", 3, 3)),
    )
    private fun state(features: List<String> = listOf(Feature.CONTAINERS)) =
        AppState(conn = Conn.Online(20), machine = Machine("m1", "laptop", features = features))

    @Before fun clearCache() { ContainersCache.last.value = null }

    @Test fun listShowsFilterCountsProjectsAndStartsAStoppedContainer() {
        val fake = FakeContainers(ok)
        rule.smallPhone { ContainersScreen(state(), onBack = {}, onOpenContainer = {}, onOpenProject = {}, onOpenTerminal = {}, source = fake) }
        rule.onNodeWithText("All 6").assertIsDisplayed()
        rule.onNodeWithText("Running 4").assertIsDisplayed()
        rule.onNodeWithText("Stopped 2").assertIsDisplayed()
        rule.onNodeWithText("Docker 27.3 · 4 running").assertIsDisplayed()
        rule.onNodeWithText("3/3 up").assertIsDisplayed()
        rule.onNodeWithText("Exit 1").assertExists()
        rule.onNodeWithText("Stopped 2").performClick()
        rule.onAllNodesWithText("compliance-postgres").assertCountEquals(0)
        rule.onNodeWithText("Start").performClick()
        rule.waitUntil { "action scratch-redis start" in fake.calls }
    }

    @Test fun dockerNotRunningOffersStartDockerAndOpensItsTerminal() {
        val fake = FakeContainers(ContainerListReply(DockerState("not_running")))
        var term = ""
        rule.smallPhone { ContainersScreen(state(), onBack = {}, onOpenContainer = {}, onOpenProject = {}, onOpenTerminal = { term = it }, source = fake) }
        rule.onNodeWithText("Docker isn't running").assertIsDisplayed()
        rule.onNodeWithTag("start-docker").performClick()
        rule.waitUntil { term == "t-start" }
        assertTrue("dockerStart" in fake.calls)
    }

    @Test fun notInstalledExplainsHowToInstall() {
        rule.smallPhone { ContainersScreen(state(), onBack = {}, onOpenContainer = {}, onOpenProject = {}, onOpenTerminal = {}, source = FakeContainers(ContainerListReply(DockerState("not_installed")))) }
        rule.onNodeWithText("Docker isn't installed").assertIsDisplayed()
        rule.onNodeWithText("How to install Docker").assertIsDisplayed()
    }

    @Test fun homeSectionIsHiddenWithoutTheFeature() {
        val fake = FakeContainers(ok)
        rule.smallPhone { HomeContainers(state(features = emptyList()), onSeeAll = {}, onOpenContainer = {}, onOpenProject = {}, source = fake) }
        rule.onAllNodesWithTag("home-containers").assertCountEquals(0)
        assertTrue(fake.calls.isEmpty())
    }

    @Test fun homeSectionIsHiddenWhenDockerIsNotInstalled() {
        rule.smallPhone { HomeContainers(state(), onSeeAll = {}, onOpenContainer = {}, onOpenProject = {}, source = FakeContainers(ContainerListReply(DockerState("not_installed")))) }
        rule.waitForIdle()
        rule.onAllNodesWithTag("home-containers").assertCountEquals(0)
    }

    @Test fun homeSectionShowsThreeRowsWithComposeAsOneAndSeeAll() {
        var seeAll = false
        var project = ""
        rule.smallPhone { HomeContainers(state(), onSeeAll = { seeAll = true }, onOpenContainer = {}, onOpenProject = { project = it }, source = FakeContainers(ok)) }
        rule.waitUntil { rule.onAllNodesWithTag("home-containers").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("storefront").performClick()
        assertEquals("storefront", project)
        rule.onAllNodesWithText("web").assertCountEquals(0) // its services are not listed one by one
        rule.onNodeWithTag("containers-see-all").performClick()
        assertTrue(seeAll)
    }

    @Test fun removeNeedsTheNameAndKeepsDataByDefault() {
        val fake = FakeContainers(ok)
        val info = ContainerInfo("pg", "compliance-postgres", mounts = listOf(ContainerMount("volume", "pg-data", destination = "/var/lib/postgresql/data", sizeBytes = 318L shl 20)))
        var removed = false
        rule.smallPhone { RemoveSheet(info, fake, onDismiss = {}, onRemoved = { removed = true }) }
        rule.onNodeWithText("Volume pg-data · 318 MB. This can't be undone.").assertIsDisplayed()
        rule.onNodeWithTag("confirm-remove").performClick()
        rule.waitForIdle()
        assertTrue(fake.calls.none { it.startsWith("remove") })
        rule.onNodeWithTag("confirm-name").performTextInput("compliance-postgres")
        rule.onNodeWithTag("confirm-remove").performClick()
        rule.waitUntil { removed }
        assertEquals("remove compliance-postgres false", fake.calls.single { it.startsWith("remove") })
    }

    @Test fun detailOffersConnectOnlyForDatabasesAndOpensTheShell() {
        val fake = FakeContainers(ok)
        fake.info = ContainerInfo("compliance-postgres", "compliance-postgres", "postgres:17", "running", kind = "postgres", ports = listOf(ContainerPort("127.0.0.1", 5432, 5432)))
        var term = ""
        rule.smallPhone { ContainerScreen(state(), "compliance-postgres", onBack = {}, onOpenTerminal = { term = it }, source = fake) }
        rule.waitUntil { rule.onAllNodesWithTag("act-connect").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Running").assertIsDisplayed()
        rule.onNodeWithTag("act-connect").performClick()
        rule.waitUntil { term == "t-db" }
        rule.waitUntil { fake.calls.any { it == "logs compliance-postgres" } }

    }

    /** The computer stops a phone's streams when it disconnects: the logs view waits, then opens a new one on reconnect. */
    @Test fun logsStartAgainAfterAReconnect() {
        val fake = FakeContainers(ok)
        fake.info = ContainerInfo("web", "web", "node:22", "running")
        var st by androidx.compose.runtime.mutableStateOf(state().copy(conn = Conn.Connecting))
        rule.smallPhone { ContainerScreen(st, "web", onBack = {}, onOpenTerminal = {}, source = fake) }
        rule.waitUntil { rule.onAllNodesWithText("Not connected · waiting to reconnect").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, fake.calls.count { it == "logs web" })
        rule.runOnIdle { st = state() }
        rule.waitUntil(5_000) { fake.calls.count { it == "logs web" } == 1 }
    }

    @Test fun detailWithoutKindHasNoConnect() {
        val fake = FakeContainers(ok)
        fake.info = ContainerInfo("web", "web", "node:22", "running")
        rule.smallPhone { ContainerScreen(state(), "web", onBack = {}, onOpenTerminal = {}, source = fake) }
        rule.waitUntil { rule.onAllNodesWithTag("act-shell").fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithTag("act-connect").assertCountEquals(0)
    }

    @Test fun newContainerStartsWithLocalOnlyAndTheProjectName() {
        val fake = FakeContainers(ok)
        var job = ""
        rule.smallPhone { NewContainerSheet(fake, "/home/u/projects/storefront", onDismiss = {}, onStarted = { job = it }) }
        rule.onNodeWithTag("tpl-redis").performClick()
        rule.onNodeWithText("Off: only this computer can connect (127.0.0.1)").assertIsDisplayed()
        rule.onNodeWithTag("start-container").performClick()
        rule.waitUntil { job == "j1" }
        assertEquals("create redis storefront-redis 6379 false", fake.calls.single { it.startsWith("create") })
    }
}
