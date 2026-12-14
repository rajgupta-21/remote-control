package dev.remotecontrol.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContainerProtocolTest {
    private fun event(json: String) = (parseFrame("""{"type":"event","sessionId":null,"seq":0,"event":$json}""") as Inbound.EventIn).frame
    private fun <T> reply(json: String, s: kotlinx.serialization.KSerializer<T>) = (parseFrame("""{"replyTo":1,"ok":true,$json}""") as Inbound.Reply).decode(s)

    @Test fun containerListDecodesEveryField() {
        val r = reply(
            """"docker":{"state":"ok","version":"27.3.1","compose":true},
            "containers":[{"id":"5c67e8a20244","name":"compliance-postgres","image":"postgres:latest","state":"running","status":"Up 10 days (healthy)",
              "health":"healthy","restarts":0,"ports":[{"ip":"127.0.0.1","hostPort":5432,"containerPort":5432,"proto":"tcp"}],
              "createdAt":"2026-10-28T08:13:50Z","startedAt":"2026-12-04T13:30:05Z","project":"postgres","service":"db","rcMade":false,"kind":"postgres"},
              {"id":"aa","name":"scratch","state":"exited","exitCode":1,"createdAt":"2026-12-01T00:00:00Z","rcMade":true,"rcProject":"shop"}],
            "projects":[{"name":"postgres","status":"running(1)","configFiles":["/home/u/p/docker-compose.yaml"],"workingDir":"/home/u/p","running":1,"total":1}]""",
            ContainerListReply.serializer(),
        )
        assertTrue(r.docker.ok)
        assertEquals("27.3.1", r.docker.version)
        assertTrue(r.docker.compose)
        val c = r.containers[0]
        assertEquals("compliance-postgres", c.name)
        assertEquals(ContainerPort("127.0.0.1", 5432, 5432, "tcp"), c.ports.single())
        assertEquals("healthy", c.health)
        assertEquals("db", c.service)
        assertEquals("postgres", c.kind)
        assertTrue(c.running)
        val s = r.containers[1]
        assertEquals(1, s.exitCode)
        assertNull(s.startedAt)
        assertNull(s.kind)
        assertTrue(s.rcMade)
        assertEquals("shop", s.rcProject)
        assertEquals(listOf("/home/u/p/docker-compose.yaml"), r.projects.single().configFiles)
        assertEquals("/home/u/p", r.projects.single().workingDir)
    }

    @Test fun dockerNotInstalledHasEmptyLists() {
        val r = reply(""""docker":{"state":"not_installed","message":"docker isn't installed"},"containers":[],"projects":[]""", ContainerListReply.serializer())
        assertFalse(r.docker.ok)
        assertEquals(DockerStates.NOT_INSTALLED, r.docker.state)
        assertFalse(r.docker.compose)
        assertTrue(r.containers.isEmpty())
    }

    @Test fun inspectDecodesMountsAndMaskedEnv() {
        val r = reply(
            """"info":{"id":"5c","name":"pg","image":"postgres:17","state":"running","restartPolicy":"unless-stopped","cmd":"postgres",
            "mounts":[{"type":"volume","name":"pg-data","destination":"/var/lib/postgresql/data","sizeBytes":333447168},{"type":"bind","source":"/h/x","destination":"/x"}],
            "env":[{"name":"POSTGRES_USER","value":"app","masked":false},{"name":"POSTGRES_PASSWORD","masked":true}]}""",
            ContainerInfoReply.serializer(),
        )
        val i = r.info
        assertEquals("unless-stopped", i.restartPolicy)
        assertEquals(listOf("pg-data"), i.volumes.map { it.name })
        assertEquals(333447168L, i.mounts[0].sizeBytes)
        assertNull(i.env[1].value)
        assertTrue(i.env[1].masked)
        assertEquals("pg", i.asContainer().name)
    }

    @Test fun smallRepliesDecode() {
        assertEquals(12.5, reply(""""stats":{"cpu":12.5,"memBytes":64000000,"memLimitBytes":8000000000,"netInBytes":1,"netOutBytes":2}""", ContainerStatsReply.serializer()).stats.cpu, 0.001)
        assertNull(reply(""""stats":{"cpu":0}""", ContainerStatsReply.serializer()).stats.volumeBytes)
        assertEquals(PortFreeReply(false, 5433), reply(""""free":false,"suggestion":5433""", PortFreeReply.serializer()))
        assertEquals("j1", reply(""""jobId":"j1"""", JobIdReply.serializer()).jobId)
        assertEquals(listOf("docker-compose.yml", "infra/compose.yaml"), reply(""""files":["docker-compose.yml","infra/compose.yaml"]""", ComposeFilesReply.serializer()).files)
        val t = reply(""""templates":[{"id":"postgres","label":"Postgres","image":"postgres:17","port":5432,"dataPath":"/var/lib/postgresql/data","password":true},{"id":"compose","label":"Compose file"}]""", TemplatesReply.serializer())
        assertEquals(5432, t.templates[0].port)
        assertNull(t.templates[1].port)
        assertNull(reply(""""x":1""", DockerStartReply.serializer()).terminal)
        assertEquals("t1", reply(""""terminal":{"termId":"t1","cwd":"/h","title":"sudo systemctl start docker"}""", DockerStartReply.serializer()).terminal?.termId)
        val rm = reply(""""volumesRemoved":["a-data"],"volumesKept":[{"name":"shared","reason":"in use"}],"docker":{"state":"ok"},"containers":[],"projects":[]""", ContainerRemoveReply.serializer())
        assertEquals(listOf("a-data"), rm.volumesRemoved)
        assertEquals("in use", rm.volumesKept.single().reason)
        assertTrue(rm.list().docker.ok)
        val ci = reply(""""project":{"name":"shop","running":2,"total":3},"problems":[{"service":"redis","containerId":"r1","state":"restarting","restarts":3,"exitCode":1,"lines":["Fatal error"]}]""", ComposeInfoReply.serializer())
        assertEquals("redis", ci.problems.single().service)
        assertEquals(3, ci.problems.single().restarts)
    }

    @Test fun containerEventsDecode() {
        val j = event("""{"kind":"container_job","job":{"jobId":"j1","kind":"create","title":"Start pg","state":"running","line":"Pulling fs layer","startedAt":"2026-12-14T10:00:00Z"}}""").event
        assertTrue(j is Event.ContainerJobEv)
        assertEquals("Pulling fs layer", (j as Event.ContainerJobEv).job.line)
        assertTrue(j.job.running)
        val l = event("""{"kind":"container_logs","streamId":"s1","lines":[{"t":"2026-12-14T17:21:04.118Z","text":"LOG: ok"},{"src":"redis","text":"Fatal","err":true}]}""").event as Event.ContainerLogs
        assertEquals("s1", l.streamId)
        assertEquals(2, l.lines.size)
        assertFalse(l.lines[0].err)
        assertTrue(l.lines[1].err)
        assertEquals("redis", l.lines[1].src)
        val e = event("""{"kind":"container_logs_end","streamId":"s1","reason":"idle"}""").event as Event.ContainerLogsEnd
        assertEquals("idle", e.reason)
        assertNull(e.message)
    }
}
