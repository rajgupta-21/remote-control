package dev.remotecontrol.state

import dev.remotecontrol.model.ComposeProblem
import dev.remotecontrol.model.ComposeProject
import dev.remotecontrol.model.Container
import dev.remotecontrol.model.ContainerJob
import dev.remotecontrol.model.ContainerListReply
import dev.remotecontrol.model.ContainerPort
import dev.remotecontrol.model.DockerState
import dev.remotecontrol.model.LogLine
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class ContainersTest {
    private val now = Instant.parse("2026-12-14T12:00:00Z")
    private fun c(name: String, state: String = "running", started: String? = null, finished: String? = null, project: String? = null, exit: Int? = null, restarts: Int = 0, health: String? = null) =
        Container(id = name, name = name, image = "img:1", state = state, startedAt = started, finishedAt = finished, project = project, exitCode = exit, restarts = restarts, health = health, createdAt = "2026-01-01T00:00:00Z")

    private val mockList = listOf(
        c("compliance-postgres"), c("web", project = "shop"), c("api", project = "shop"), c("redis", "restarting", project = "shop", restarts = 3),
        c("scratch-redis", "exited", finished = "2026-12-14T10:00:00Z", exit = 0), c("migrate-once", "exited", exit = 1),
    )

    @Test fun filterCountsMatchTheMockup() {
        assertEquals(mapOf(ContainerFilter.All to 6, ContainerFilter.Running to 4, ContainerFilter.Stopped to 2), filterCounts(mockList))
        assertEquals(listOf("scratch-redis", "migrate-once"), mockList.filterBy(ContainerFilter.Stopped).map { it.name })
    }

    @Test fun homeRowsGroupComposeAndPreferRunningThenRecent() {
        val r = ContainerListReply(
            DockerState("ok"),
            listOf(
                c("old-stopped", "exited", finished = "2026-11-01T00:00:00Z"),
                c("pg", started = "2026-12-04T00:00:00Z"),
                c("web", started = "2026-12-14T09:00:00Z", project = "shop"), c("api", started = "2026-12-14T09:00:00Z", project = "shop"),
                c("recent-stopped", "exited", finished = "2026-12-14T10:00:00Z"),
            ),
            listOf(ComposeProject("shop", running = 2, total = 2)),
        )
        val rows = homeRows(r)
        assertEquals(3, rows.size)
        assertEquals("shop", (rows[0] as HomeRow.Project).p.name) // running, used most recently
        assertEquals("pg", (rows[1] as HomeRow.Box).c.name)
        assertEquals("recent-stopped", (rows[2] as HomeRow.Box).c.name)
    }

    @Test fun homeRowsShowContainersOfUnknownProjectsAlone() {
        val r = ContainerListReply(DockerState("ok"), listOf(c("x", project = "gone")), emptyList())
        assertEquals(HomeRow.Box(r.containers[0]), homeRows(r).single())
    }

    @Test fun wordsForStates() {
        assertEquals("up 10 days", stateWords(c("a", started = "2026-12-04T11:00:00Z"), now))
        assertEquals("restarting (3×)", stateWords(c("a", "restarting", restarts = 3), now))
        assertEquals("stopped 2 h ago", stateWords(c("a", "exited", finished = "2026-12-14T10:00:00Z", exit = 0), now))
        assertEquals("exited (1) 1 day ago", stateWords(c("a", "exited", finished = "2026-12-13T10:00:00Z", exit = 1), now))
        assertEquals("stopped", stateWords(c("a", "exited", finished = "0001-01-01T00:00:00Z"), now))
        assertEquals("shop · img:1 · healthy · up 3 h", containerSubtitle(c("a", started = "2026-12-14T09:00:00Z", project = "shop", health = "healthy"), now))
    }

    @Test fun pills() {
        assertEquals(Pill("Restarting", PillTone.Warn), problemPill(c("a", "restarting")))
        assertEquals(Pill("Exit 1", PillTone.Bad), problemPill(c("a", "exited", exit = 1)))
        assertNull(problemPill(c("a", "exited", exit = 0)))
        assertNull(problemPill(c("a")))
        assertEquals(Pill("Running · healthy", PillTone.Run), statePill(c("a", health = "healthy")))
        assertEquals(Pill("Stopped", PillTone.Off), statePill(c("a", "exited", exit = 0)))
        assertEquals(Pill("2 running · 1 restarting", PillTone.Warn), composeSummary(listOf(c("w"), c("a"), c("r", "restarting"))))
        assertEquals(Pill("Stopped", PillTone.Off), composeSummary(emptyList()))
        assertEquals("3/3 up", projectUpText(ComposeProject("s", running = 3, total = 3)))
        assertNull(projectUpText(ComposeProject("s", running = 0, total = 2)))
    }

    @Test fun portsAndPaths() {
        assertEquals(":5432", mainPort(c("a").copy(ports = listOf(ContainerPort("127.0.0.1", 5432, 5432)))))
        assertNull(mainPort(c("a")))
        assertEquals("127.0.0.1:5432 → 5432", portText(ContainerPort("127.0.0.1", 5432, 5432)))
        assertEquals("all:53 → 53/udp", portText(ContainerPort("0.0.0.0", 53, 53, "udp")))
        assertEquals("~/projects/shop", tildePath("/home/raj/projects/shop"))
        assertEquals("/srv/x", tildePath("/srv/x"))
        assertEquals("Docker 27.3 · 4 running", dockerHeadline(ContainerListReply(DockerState("ok", "27.3.1"), mockList)))
    }

    @Test fun bytes() {
        assertEquals("61 MB", formatBytes(61L * 1024 * 1024))
        assertEquals("7.6 GB", formatBytes((7.6 * 1024 * 1024 * 1024).toLong()))
        assertEquals("512 B", formatBytes(512))
        assertEquals("1.2%", formatCpu(1.2))
        assertEquals("45%", formatCpu(45.4))
    }

    @Test fun logsAreCappedAndFiltered() {
        val many = (1..2500).map { LogLine(text = "line $it") }
        val kept = emptyList<LogLine>().appendCapped(many.take(1500)).appendCapped(many.drop(1500))
        assertEquals(LOG_CAP, kept.size)
        assertEquals("line 501", kept.first().text)
        assertEquals("line 2500", kept.last().text)
        val l = listOf(LogLine(text = "ERROR: duplicate key"), LogLine(src = "redis", text = "ready"), LogLine(text = "WARNING: no transaction"))
        assertEquals(1, l.matching("REDIS").size)
        assertEquals(3, l.matching(" ").size)
        assertEquals(LogLevel.Error, logLevel(l[0]))
        assertEquals(LogLevel.Normal, logLevel(l[1]))
        assertEquals(LogLevel.Warn, logLevel(l[2]))
        assertEquals(LogLevel.Error, logLevel(LogLine(text = "Fatal error: can't open config file")))
        assertEquals("17:21:04.118", logTime("2026-12-14T17:21:04.118123456Z", ZoneOffset.UTC))
        assertNull(logTime("nope"))
    }

    @Test fun jobsNeverGoBackToRunning() {
        val run = ContainerJob("j1", state = "running", line = "pulling", startedAt = "2026-12-14T10:00:00Z")
        val done = run.copy(state = "done", message = "Started")
        var m = emptyMap<String, ContainerJob>().withJob(run)
        assertTrue(m["j1"]!!.running)
        m = m.withJob(done)
        assertEquals("done", m["j1"]!!.state)
        assertEquals("done", m.withJob(run)["j1"]!!.state) // a late poll
        val big = (1..40).fold(emptyMap<String, ContainerJob>()) { acc, i -> acc.withJob(ContainerJob("j$i", startedAt = "2026-12-14T10:%02d:00Z".format(i))) }
        assertEquals(30, big.size)
        assertTrue("j40" in big && "j1" !in big)
    }

    @Test fun validation() {
        assertNull(nameProblem("storefront-redis"))
        assertTrue(nameProblem("-bad") != null)
        assertTrue(nameProblem("has space") != null)
        assertTrue(nameProblem("") != null)
        assertEquals(5432, parsePort(" 5432 "))
        assertNull(parsePort("0"))
        assertNull(parsePort("70000"))
        assertNull(parsePort("abc"))
        assertEquals("storefront-redis", defaultName("/home/u/projects/storefront", "redis"))
        assertEquals("my-app-postgres", defaultName("/x/my app", "postgres"))
        assertEquals("redis", defaultName(null, "redis"))
        assertNull(createProblem(CreateForm("redis", name = "r", hostPort = 6379)))
        assertEquals("Enter a port from 1 to 65535.", createProblem(CreateForm("redis", name = "r")))
        assertTrue(createProblem(CreateForm("custom", name = "r", hostPort = 80, image = "nginx", containerPort = 80, keepData = true)) != null)
        assertNull(createProblem(CreateForm("custom", name = "r", hostPort = 80, image = "nginx", containerPort = 80, keepData = true, dataPath = "/data")))
        assertTrue(createProblem(CreateForm("custom", name = "r", hostPort = 80, image = "nginx", containerPort = 80, keepData = false, env = listOf("1BAD" to "x"))) != null)
        assertEquals("Choose a compose file.", createProblem(CreateForm("compose", cwd = "/p")))
    }

    @Test fun createBodies() {
        val b = ContainerBodies.create(CreateForm("redis", name = "r", hostPort = 6379, cwd = "/p", keepData = true, reachable = false), dryRun = true)
        assertEquals(JsonPrimitive("redis"), b["template"])
        assertEquals(JsonPrimitive(true), b["dryRun"])
        assertEquals(JsonPrimitive(6379), b["hostPort"])
        assertEquals(JsonPrimitive(false), b["reachable"])
        assertFalse("env" in b || "image" in b)
        val custom = ContainerBodies.create(CreateForm("custom", name = "n", hostPort = 8080, image = "nginx:1.27", containerPort = 80, keepData = true, dataPath = "/usr/share/nginx/html", env = listOf("A" to "1", "" to "skip")), dryRun = false)
        assertFalse("dryRun" in custom)
        assertEquals(1, custom["env"]!!.jsonArray.size)
        assertEquals(JsonPrimitive("A"), custom["env"]!!.jsonArray[0].jsonObject["name"])
        val compose = ContainerBodies.create(CreateForm("compose", name = "ignored", cwd = "/p", composeFile = "docker-compose.yml"), dryRun = false)
        assertEquals(setOf("template", "cwd", "composeFile"), compose.keys)
        assertEquals(setOf("containerId", "cols", "rows"), ContainerBodies.shell("c", false, 80, 24).keys)
        assertEquals(JsonPrimitive(true), ContainerBodies.shell("c", true, 80, 24)["connect"])
    }

    @Test fun fixPromptCarriesTheErrorLines() {
        val p = fixPrompt(ComposeProject("shop", configFiles = listOf("/p/docker-compose.yml")), ComposeProblem("redis", "r1", "restarting", 3, 1, listOf("Fatal error: can't open config file")))
        assertTrue(p.contains("\"redis\""))
        assertTrue(p.contains("keeps restarting"))
        assertTrue(p.contains("/p/docker-compose.yml"))
        assertTrue(p.contains("Fatal error: can't open config file"))
    }
}
