package dev.remotecontrol.knowledge

import dev.remotecontrol.model.KEdge
import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KJob
import dev.remotecontrol.model.KNode
import dev.remotecontrol.model.KProposal
import dev.remotecontrol.model.KSettings
import dev.remotecontrol.model.KType
import dev.remotecontrol.model.KUpdate
import dev.remotecontrol.model.KVault
import dev.remotecontrol.model.NotesProject
import dev.remotecontrol.model.RcJson
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class KnowledgeTest {
    private fun n(id: String, type: String, project: String? = null, summary: String? = null) = KNode(id, type, id.substringAfter(':'), summary, project)
    private val g = KGraph(
        listOf(
            n("chat:1", KType.CHAT, "rc", "Fixed by [[Stop by sending count 0]] and [[Foreground services|services]]."),
            n("code:Live.kt", KType.CODE, "rc"),
            n("decision:stop", KType.DECISION, "rc").copy(label = "Stop by sending count 0"),
            n("topic:fg", KType.TOPIC).copy(label = "Foreground services"),
            n("chat:2", KType.CHAT, "shop"),
            n("topic:cart", KType.TOPIC),
            n("design:shop#a", KType.DESIGN, "shop"),
        ),
        listOf(
            KEdge("chat:1", "code:Live.kt", "touched"), KEdge("chat:1", "decision:stop", "decided"), KEdge("code:Live.kt", "topic:fg", "about"),
            KEdge("chat:2", "topic:cart", "about"), KEdge("design:shop#a", "chat:2", "made"),
        ),
    )

    @Test fun decodesTheContractShapes() {
        val job = RcJson.decodeFromString(KJob.serializer(), """{"state":"ready","steps":[{"label":"Read 42 messages","state":"done"},{"label":"Found 3 ideas","state":"running","detail":"x"}],
            "proposal":{"nodes":[{"id":"chat:s","type":"chat","label":"A","createdAt":"t","updatedAt":"t","extra":1}],"edges":[{"from":"chat:s","to":"topic:x","kind":"about"}],"newNodes":1,"newEdges":1,"updatedNodes":0}}""")
        assertEquals("ready", job.state)
        assertEquals(2, job.steps.size)
        assertEquals("x", job.steps[1].detail)
        assertEquals("about", job.proposal!!.edges.single().kind)
        val s = RcJson.decodeFromString(KSettings.serializer(), "{}")
        assertEquals(KSettings(false, true, true, true, false, KUpdate.MANUAL, false, KVault(false, "~/rc-knowledge")), s)
    }

    @Test fun requestsUseTheDocumentedNamesAndBodies() = runBlocking {
        val sent = mutableListOf<Pair<String, JsonObject>>()
        val src = RequestKnowledge { t, b, _ ->
            sent += t to b
            when (t) {
                "knowledgeSettings", "knowledgeSetSettings" -> buildJsonObject { put("settings", buildJsonObject { put("enabled", true) }) }
                "knowledgeAddSession", "knowledgeRebuild" -> buildJsonObject { put("jobId", "j1") }
                "knowledgeCommit" -> buildJsonObject { put("newNodes", 2) }
                else -> JsonObject(emptyMap())
            }
        }
        assertTrue(src.settings().enabled)
        src.setSettings(buildJsonObject { put("memory", true) })
        src.graph("rc"); src.graph()
        assertEquals("j1", src.addSession("s1"))
        src.addSession("s2", commit = true)
        src.job("j1"); assertEquals(2, src.commit("j1").newNodes); src.discard("j1")
        assertEquals("j1", src.rebuild()); src.delete()
        assertEquals(
            listOf("knowledgeSettings", "knowledgeSetSettings", "knowledgeGraph", "knowledgeGraph", "knowledgeAddSession", "knowledgeAddSession",
                "knowledgeJob", "knowledgeCommit", "knowledgeDiscard", "knowledgeRebuild", "knowledgeDelete"),
            sent.map { it.first },
        )
        assertEquals("""{"patch":{"memory":true}}""", sent[1].second.toString())
        assertEquals("""{"project":"rc"}""", sent[2].second.toString())
        assertEquals("{}", sent[3].second.toString())
        assertEquals("""{"sessionId":"s1"}""", sent[4].second.toString())
        assertEquals("""{"sessionId":"s2","commit":true}""", sent[5].second.toString())
        assertEquals("""{"jobId":"j1"}""", sent[6].second.toString())
    }

    @Test fun patchHasOnlyWhatChanged() {
        val a = KSettings()
        assertEquals("{}", settingsPatch(a, a).toString())
        assertEquals("""{"enabled":true,"update":"daily"}""", settingsPatch(a, a.copy(enabled = true, update = KUpdate.DAILY)).toString())
        val p = settingsPatch(a, a.copy(vault = KVault(true, "~/notes")))
        assertEquals(JsonPrimitive(true), p["vault"]!!.jsonObject["enabled"])
        assertEquals(JsonPrimitive("~/notes"), p["vault"]!!.jsonObject["path"])
    }

    @Test fun projectScopeKeepsLinkedTopicsAndDecisions() {
        val rc = scopeGraph(g, "rc")
        assertEquals(setOf("chat:1", "code:Live.kt", "decision:stop", "topic:fg"), rc.nodes.map { it.id }.toSet())
        assertEquals(3, rc.edges.size)
        val shop = scopeGraph(g, "shop")
        assertEquals(setOf("chat:2", "topic:cart", "design:shop#a"), shop.nodes.map { it.id }.toSet())
        assertEquals(g, scopeGraph(g, null))
        assertEquals(listOf("rc", "shop"), projectsIn(g))
    }

    @Test fun typeFilterAndAround() {
        val noCode = filterTypes(g, KType.ALL.toSet() - KType.CODE)
        assertFalse(noCode.nodes.any { it.type == KType.CODE })
        assertFalse(noCode.edges.any { it.from == "code:Live.kt" || it.to == "code:Live.kt" })
        assertEquals(setOf("chat:1", "code:Live.kt", "decision:stop"), around(g, "chat:1", 1).nodes.map { it.id }.toSet())
        assertEquals(setOf("chat:1", "code:Live.kt", "decision:stop", "topic:fg"), around(g, "chat:1", 2).nodes.map { it.id }.toSet())
        assertTrue(around(g, "missing").nodes.isEmpty())
    }

    @Test fun noteGroupsByTypeWithBacklinks() {
        val chat = g.nodes.first { it.id == "chat:1" }
        val groups = noteGroups(g, chat)
        assertEquals(listOf("Decisions made here", "Code it touched"), groups.map { it.title })
        // the topic is linked only through [[…]] from the chat: it lists the chat under "Linked from"
        val topic = g.nodes.first { it.id == "topic:fg" }
        val tg = noteGroups(g, topic)
        assertEquals(listOf("Code", "Linked from"), tg.map { it.title })
        assertEquals("chat:1", tg.last().nodes.single().id)
    }

    private fun note(id: String, project: String = "rc", ghost: Boolean = false) =
        KNode(id, KType.NOTE, id.substringAfterLast('/').removeSuffix(".md"), null, project, ghost = ghost)

    @Test fun noteActionsByKind() {
        val written = note("written:rc/A.md")
        val ghost = note("ghost:rc/b", ghost = true)
        assertEquals(listOf(NoteAction.Edit, NoteAction.Rename, NoteAction.Delete), noteActions(written, true))
        assertEquals(listOf(NoteAction.CreateThis), noteActions(ghost, true))
        assertEquals(listOf(NoteAction.KeepAsMine), noteActions(n("decision:x", KType.DECISION), true))
        assertEquals(listOf(NoteAction.KeepAsMine), noteActions(n("topic:x", KType.TOPIC), true))
        assertTrue(noteActions(n("chat:x", KType.CHAT), true).isEmpty())
        assertTrue(noteActions(n("code:x", KType.CODE), true).isEmpty())
        listOf(written, ghost, n("decision:x", KType.DECISION), n("topic:x", KType.TOPIC)).forEach { assertTrue(noteActions(it, false).isEmpty()) }
    }

    @Test fun linksFromANoteAreNotesAndBacklinksOnTheOtherSide() {
        val a = note("written:rc/A.md"); val b = note("written:rc/B.md"); val ghost = note("ghost:rc/c", ghost = true)
        val graph = KGraph(listOf(a, b, ghost), listOf(KEdge(a.id, b.id, "links"), KEdge(a.id, ghost.id, "links")))
        val onA = noteGroups(graph, a)
        assertEquals(listOf("Notes"), onA.map { it.title })
        assertEquals(listOf(b.id, ghost.id), onA.single().nodes.map { it.id })
        val onB = noteGroups(graph, b)
        assertEquals(listOf("Backlinks"), onB.map { it.title })
        assertEquals(listOf(a.id), onB.single().nodes.map { it.id })
    }

    @Test fun mutualLinksShowInBothGroups() {
        val a = note("written:rc/A.md"); val b = note("written:rc/B.md")
        val graph = KGraph(listOf(a, b), listOf(KEdge(a.id, b.id, "links"), KEdge(b.id, a.id, "links")))
        assertEquals(listOf("Notes", "Backlinks"), noteGroups(graph, a).map { it.title })
    }

    @Test fun aNoteLinkedByAnotherEdgeKindIsListedUnderNotes() {
        val a = note("written:rc/A.md"); val d = n("decision:x", KType.DECISION)
        val graph = KGraph(listOf(a, d), listOf(KEdge(d.id, a.id, "about")))
        assertEquals(listOf("Notes"), noteGroups(graph, d).map { it.title })
        assertEquals(listOf("Decisions"), noteGroups(graph, a).map { it.title })
    }

    @Test fun wikiLinksSplitAndResolve() {
        val s = wikiSegments("Fixed by [[Stop by sending count 0]] and [[Foreground services|services]].")
        assertEquals(listOf("Fixed by ", "Stop by sending count 0", " and ", "Foreground services", "."), s.map { it.text })
        assertEquals(listOf(false, true, false, true, false), s.map { it.link })
        assertEquals(listOf(Segment("plain", false)), wikiSegments("plain"))
        assertTrue(wikiSegments("").isEmpty())
        assertEquals("decision:stop", findByLabel(g, "stop BY sending count 0")!!.id)
        assertNull(findByLabel(g, "nope"))
    }

    @Test fun searchRanksPrefixFirst() {
        val r = searchNotes(g, "fo")
        assertEquals("topic:fg", r.first().id)
        assertTrue(searchNotes(g, "   ").isEmpty())
        assertEquals(listOf("code:Live.kt"), searchNotes(g, "live").map { it.id })
    }

    @Test fun labelRules() {
        assertFalse(showLabel(1f, 2, near = false, hot = false))
        assertTrue(showLabel(1.2f, 0, near = false, hot = false)) // zoomed in
        assertTrue(showLabel(0.5f, 6, near = false, hot = false)) // well linked
        assertTrue(showLabel(0.5f, 0, near = true, hot = false)) // around the selection
        assertTrue(showLabel(0.5f, 0, near = false, hot = true)) // new in the sheet
    }

    @Test fun words() {
        assertEquals("Dec 10", noteDate("2026-12-10T09:00:00Z", ZoneId.of("UTC")))
        assertNull(noteDate(""))
        assertEquals("Chats", typePlural(KType.CHAT))
        assertEquals("Code", typePlural(KType.CODE))
        assertEquals("38 notes · 63 links · tap a dot", graphHint(38, 63))
        assertEquals("1 note · 1 link · tap a dot", graphHint(1, 1))
        assertEquals("6 new notes · 9 new links · 2 notes updated", proposalCounts(KProposal(newNodes = 6, newEdges = 9, updatedNodes = 2)))
        assertEquals("src/a.kt", relativeTo("/p/x/src/a.kt", "/p/x/"))
        assertEquals("/q/a.kt", relativeTo("/q/a.kt", "/p/x"))
    }

    @Test fun reposFromTheCodeMap() {
        // the flag goes out only when asked for, so an older daemon's reply is unchanged
        assertEquals("""{"repos":true}""", KnowledgeBodies.graph(null, repos = true).toString())
        assertEquals("""{"project":"shop","notes":true,"repos":true}""", KnowledgeBodies.graph("shop", notes = true, repos = true).toString())
        assertEquals("{}", KnowledgeBodies.graph(null).toString())
        // chips: repos only with the codeMap feature, written notes only with notes
        assertEquals(listOf(KType.CHAT, KType.CODE, KType.DECISION, KType.TOPIC, KType.DESIGN), chipTypes(notes = false, repos = false))
        assertEquals(KType.ALL, chipTypes(notes = true, repos = true))
        assertEquals("Repos", typePlural(KType.REPO))
        assertEquals("Repo", typeLabel(KType.REPO))
        // a reply with repo nodes and repo edges decodes, filters and groups like any other note
        val g = RcJson.decodeFromString(KGraph.serializer(), """{"nodes":[
            {"id":"repo:/w/api","type":"repo","label":"api","summary":"Orders API · TypeScript · 12 files","project":"shop","path":"/w/api"},
            {"id":"repo:/w/lib","type":"repo","label":"lib","project":"shop","path":"/w/lib"},
            {"id":"code:/w/api/a.ts","type":"code","label":"a.ts","project":"shop"}],
            "edges":[{"from":"repo:/w/api","to":"repo:/w/lib","kind":"depends"},{"from":"repo:/w/api","to":"code:/w/api/a.ts","kind":"contains"}]}""")
        assertEquals(listOf("repo:/w/api", "repo:/w/lib"), filterTypes(g, setOf(KType.REPO)).nodes.map { it.id })
        assertEquals(3, scopeGraph(g, "shop").nodes.size)
        val api = g.nodes.first()
        assertEquals(listOf("Code" to listOf("a.ts"), "Connected repos" to listOf("lib")), noteGroups(g, api).map { it.title to it.nodes.map { n -> n.label } })
        assertEquals(listOf("Connected repos" to listOf("api")), noteGroups(g, g.nodes[1]).map { it.title to it.nodes.map { n -> n.label } })
        assertEquals(listOf("Repos" to listOf("api")), noteGroups(g, g.nodes[2]).map { it.title to it.nodes.map { n -> n.label } })
    }

    @Test fun askPromptNamesTheNoteAndNeighbours() {
        val chat = g.nodes.first { it.id == "chat:1" }
        val p = askPrompt(chat, linksOf(g, "chat:1").map { it.first })
        assertTrue(p, p.startsWith("About \"1\" (chat) from my knowledge graph. Fixed by Stop by sending count 0 and Foreground services."))
        assertTrue(p, p.contains("Related notes: Live.kt (code), Stop by sending count 0 (decision)."))
        assertTrue(p.endsWith("\n\n"))
    }

    @Test fun previewMergesAndMarksNew() {
        val p = KProposal(listOf(n("chat:3", KType.CHAT, "rc"), g.nodes.first { it.id == "topic:fg" }), listOf(KEdge("chat:3", "topic:fg", "about")), 1, 1, 1)
        assertEquals(setOf("chat:3"), newNodeIds(g, p))
        val pv = previewGraph(g, p)
        assertEquals(setOf("chat:3", "topic:fg", "code:Live.kt"), pv.nodes.map { it.id }.toSet())
        assertTrue(pv.edges.any { it.from == "chat:3" })
    }

    @Test fun notesBodies() {
        assertEquals("""{"project":"rc","notes":true}""", KnowledgeBodies.graph("rc", notes = true).toString())
        assertEquals("{}", KnowledgeBodies.graph(null, false).toString())
        assertEquals(
            """{"project":"My learning","title":"Coroutines","body":"x"}""",
            KnowledgeBodies.saveNote("My learning", "Coroutines", "x", id = null, baseMtime = null, baseHash = null).toString(),
        )
        assertEquals(
            """{"project":"p","title":"T","body":"b","noteId":"written:p/T.md","baseMtime":5,"baseHash":"h"}""",
            KnowledgeBodies.saveNote("p", "T", "b", id = "written:p/T.md", baseMtime = 5, baseHash = "h").toString(),
        )
        assertEquals("""{"noteId":"written:p/T.md"}""", KnowledgeBodies.noteId("written:p/T.md").toString())
        assertEquals("""{"noteId":"written:p/T.md","title":"N"}""", KnowledgeBodies.rename("written:p/T.md", "N").toString())
        assertEquals("""{"nodeId":"topic:x"}""", KnowledgeBodies.keepNote("topic:x", null).toString())
        assertEquals("""{"nodeId":"decision:d","project":"rc"}""", KnowledgeBodies.keepNote("decision:d", "rc").toString())
    }

    @Test fun decodesNoteNodes() {
        val g = RcJson.decodeFromString(
            KGraph.serializer(),
            """{"nodes":[{"id":"written:rc/A.md","type":"note","label":"A","personal":true},{"id":"ghost:rc/b","type":"note","label":"B","ghost":true}],""" +
                """"edges":[{"from":"written:rc/A.md","to":"ghost:rc/b","kind":"links"}]}""",
        )
        assertTrue(g.nodes[0].personal); assertFalse(g.nodes[0].ghost)
        assertTrue(g.nodes[1].ghost); assertFalse(g.nodes[1].personal)
        assertEquals("links", g.edges[0].kind)
        assertEquals("Note", typeLabel(KType.NOTE)); assertEquals("My notes", typePlural(KType.NOTE))
        assertEquals(listOf(KType.NOTE, KType.REPO), KType.ALL.takeLast(2))
    }

    @Test fun requestKnowledgeSendsNoteRequests() = runBlocking {
        val sent = mutableListOf<Pair<String, JsonObject>>()
        val timeouts = mutableMapOf<String, Long?>()
        val src = RequestKnowledge { t, b, ms ->
            sent += t to b
            timeouts[t] = ms
            when (t) {
                "notesProjects" -> buildJsonObject { put("projects", buildJsonArray { add(buildJsonObject { put("name", "rc"); put("personal", true); put("notes", 3) }) }) }
                "notesCreateProject" -> buildJsonObject { put("name", "My learning") }
                "noteRead" -> buildJsonObject { put("id", "written:rc/A.md"); put("title", "A"); put("project", "rc"); put("body", "hi") }
                "noteSave" -> buildJsonObject { put("id", "written:rc/A.md"); put("conflict", true) }
                "noteRename" -> buildJsonObject { put("id", "written:rc/B.md"); put("relinked", 2) }
                "noteKeep" -> buildJsonObject { put("id", "written:rc/K.md") }
                "noteDraft" -> buildJsonObject { put("body", "drafted") }
                else -> JsonObject(emptyMap())
            }
        }
        assertEquals(listOf(NotesProject("rc", true, 3)), src.projects())
        assertEquals("My learning", src.createProject("My learning"))
        assertEquals("hi", src.readNote("written:rc/A.md").body)
        assertTrue(src.saveNote("rc", "A", "x").conflict)
        assertEquals(2, src.renameNote("written:rc/A.md", "B").relinked)
        src.deleteNote("written:rc/B.md")
        assertEquals("written:rc/K.md", src.keepNote("topic:x"))
        assertEquals("drafted", src.draftNote("rc", "A", "", "write"))
        src.graph("rc", notes = true)
        assertEquals(RequestKnowledge.DRAFT_TIMEOUT_MS, timeouts["noteDraft"])
        assertTrue("draft waits longer than the daemon's 90 s", RequestKnowledge.DRAFT_TIMEOUT_MS > 90_000L)
        assertEquals(RequestKnowledge.GRAPH_TIMEOUT_MS, timeouts["knowledgeGraph"])
        assertEquals(
            listOf("notesProjects", "notesCreateProject", "noteRead", "noteSave", "noteRename", "noteDelete", "noteKeep", "noteDraft", "knowledgeGraph"),
            sent.map { it.first },
        )
        assertEquals("""{"project":"rc","notes":true}""", sent.last().second.toString())
        // A request frame already has its own top-level `id`; note bodies must not carry one.
        val noteBodies = sent.filter { it.first in setOf("noteRead", "noteSave", "noteRename", "noteDelete") }
        assertEquals(4, noteBodies.size)
        noteBodies.forEach { assertFalse("${it.first} body has top-level id", it.second.containsKey("id")) }
        assertEquals("written:rc/A.md", sent.first { it.first == "noteRead" }.second["noteId"]?.jsonPrimitive?.content)
        assertEquals("written:rc/B.md", sent.first { it.first == "noteDelete" }.second["noteId"]?.jsonPrimitive?.content)
    }
}
