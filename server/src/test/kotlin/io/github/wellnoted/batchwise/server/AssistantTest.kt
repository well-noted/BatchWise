package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.server.assistant.AssistantAgent
import io.github.wellnoted.batchwise.server.assistant.AssistantHistoryMessage
import io.github.wellnoted.batchwise.server.assistant.AssistantService
import io.github.wellnoted.batchwise.server.assistant.ClaudeCodeAgent
import io.github.wellnoted.batchwise.server.assistant.CodexAgent
import io.github.wellnoted.batchwise.server.assistant.Launcher
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO as ClientCIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Fake CLIs (Python, like the real tools' I/O) that really call the BatchWise MCP
 * endpoint with the credentials the bridge hands them.
 */
private val FAKE_CLAUDE = """
#!/usr/bin/env python3
import json, sys, urllib.request, uuid, time, os
sys.stdin.reconfigure(encoding="utf-8"); sys.stdout.reconfigure(encoding="utf-8")
args = sys.argv[1:]
def opt(name):
    return args[args.index(name) + 1] if name in args else None
if os.environ.get("FAKE_FAIL"):
    print("simulated failure: not signed in", file=sys.stderr); sys.exit(1)
assert "--tools=" in args and "--strict-mcp-config" in args and opt("--permission-mode") == "dontAsk", args
assert opt("--allowedTools") == "mcp__batchwise", args
assert "BatchWise" in open(opt("--append-system-prompt-file")).read(), args
assert not any('"' in a or "\n" in a for a in args), "arguments must survive Windows quoting: %r" % args
cfg = json.load(open(opt("--mcp-config")))["mcpServers"]["batchwise"]
msg = json.loads(sys.stdin.readline())
content = msg["message"]["content"]
images = [c for c in content if c["type"] == "image"]
text = [c for c in content if c["type"] == "text"][0]["text"]
sid = opt("--resume") or "sess-" + uuid.uuid4().hex[:8]
def emit(o): print(json.dumps(o), flush=True)
emit({"type": "system", "subtype": "init", "session_id": sid, "tools": ["mcp__batchwise__set_meal"]})
if "slow" in text:
    emit({"type": "assistant", "session_id": sid, "message": {"content": [{"type": "text", "text": "Working on it"}]}})
    time.sleep(30)
def call(tool, arguments):
    body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": tool, "arguments": arguments}}).encode()
    req = urllib.request.Request(cfg["url"], data=body, headers={**cfg["headers"], "Content-Type": "application/json", "Accept": "application/json, text/event-stream"})
    res = json.load(urllib.request.urlopen(req))["result"]
    return res["content"][0]["text"], bool(res.get("isError"))
calls = [("set_meal", {"date": "2026-10-20", "occasion": "lunch", "people": ["thomas"], "external_name": "Chicken and rice bowl", "kcal": 440, "protein_g": 38})]
if "guest" in text:
    calls.append(("add_guest", {"name": "Ian", "sex": "male", "height_cm": 178, "weight_kg": 82}))
for i, (tool, a) in enumerate(calls):
    emit({"type": "assistant", "session_id": sid, "message": {"content": [{"type": "tool_use", "id": f"t{i}", "name": "mcp__batchwise__" + tool, "input": a}]}})
    out, err = call(tool, a)
    emit({"type": "user", "session_id": sid, "message": {"content": [{"type": "tool_result", "tool_use_id": f"t{i}", "content": [{"type": "text", "text": out}], "is_error": err}]}})
reply = f"Logged lunch: about 440 kcal. images={len(images)} resumed={opt('--resume') is not None} model={opt('--model')} context={text.splitlines()[0]} history={'continues from another assistant' in text} saw_codex_reply={'Assistant (codex): Logged tacos' in text}"
emit({"type": "assistant", "session_id": sid, "message": {"content": [{"type": "text", "text": reply}]}})
emit({"type": "result", "subtype": "success", "is_error": False, "result": reply, "session_id": sid})
""".trimIndent()

private val FAKE_CODEX = """
#!/usr/bin/env python3
import json, sys, urllib.request, uuid, os
sys.stdin.reconfigure(encoding="utf-8"); sys.stdout.reconfigure(encoding="utf-8")
args = sys.argv[1:]
assert args[0] == "app-server", args
conf = dict(a.split("=", 1) for a in args[1:] if "=" in a)
url = conf.get("mcp_servers.batchwise.url")
token = os.environ.get(conf.get("mcp_servers.batchwise.bearer_token_env_var", ""), "")
# fake_mode: "no-batchwise" (connects without its tools), "unreachable" (the required server fails), "leak" (another server stays on).
mode = conf.get("fake_mode", "")
# The user's own config.toml, as config/read reports it: BatchWise's server from the command line plus two of theirs.
user_servers = {"batchwise": {"url": url}, "node_repl": {"command": "node"}, "batchwise-local": {"command": "npx"}}
def send(o): print(json.dumps(o), flush=True)
def recv():
    line = sys.stdin.readline()
    if not line: sys.exit(0)
    return json.loads(line)
thread = None
model = None
images = 0
while True:
    m = recv()
    method = m.get("method")
    if method == "initialize": send({"id": m["id"], "result": {"userAgent": "fake"}})
    elif method == "initialized": pass
    elif method == "model/list":
        if m["params"].get("cursor") is None:
            send({"id": m["id"], "result": {"data": [
                {"id": "m1", "model": "gpt-fake-codex", "displayName": "GPT Fake Codex", "description": "For code", "hidden": False, "isDefault": True, "inputModalities": ["text", "image"]},
                {"id": "m2", "model": "gpt-hidden", "displayName": "Hidden", "description": "", "hidden": True, "isDefault": False},
            ], "nextCursor": "p2"}})
        else:
            send({"id": m["id"], "result": {"data": [
                {"id": "m3", "model": "gpt-fake-mini", "displayName": "GPT Fake Mini", "description": "Quick", "hidden": False, "isDefault": False, "inputModalities": ["text"]},
            ], "nextCursor": None}})
    elif method == "config/read": send({"id": m["id"], "result": {"config": {"model": "gpt-user", "mcp_servers": user_servers}}})
    elif method in ("thread/start", "thread/resume"):
        p = m["params"]
        assert p["sandbox"] == "read-only" and p["approvalPolicy"] == "never", p
        assert conf.get("mcp_servers.batchwise.required") == "true" and conf.get("features.plugins") == "false", args
        assert conf.get("notify") == "[]" and conf.get("web_search") == "disabled" and conf.get("features.shell_tool") == "false", args
        assert "features.code_mode_host" not in conf, "models that call tools from JavaScript need it"
        assert not any('"' in a or "\n" in a for a in args), "arguments must survive Windows quoting: %r" % args
        assert p["config"] == {"mcp_servers.batchwise-local.enabled": False, "mcp_servers.node_repl.enabled": False}, p
        if mode == "unreachable":
            send({"id": m["id"], "error": {"code": -32603, "message": "error creating thread: Fatal error: Failed to initialize session: required MCP servers failed to initialize: batchwise: timed out handshaking with MCP server after 20s"}})
            continue
        thread = p.get("threadId") or "thr-" + uuid.uuid4().hex[:8]
        model = p.get("model")
        send({"id": m["id"], "result": {"thread": {"id": thread}}})
    elif method == "mcpServerStatus/list":
        assert m["params"]["threadId"] == thread, m
        bw = {"name": "batchwise", "runtimeStatus": "connected", "tools": {"set_meal": {"name": "set_meal"}}}
        if mode == "no-batchwise": bw = {"name": "batchwise", "runtimeStatus": "failed", "tools": {}}
        other = "connected" if mode == "leak" else "disabled"
        send({"id": m["id"], "result": {"data": [bw, {"name": "node_repl", "runtimeStatus": other, "tools": {}}, {"name": "batchwise-local", "runtimeStatus": "disabled", "tools": {}}], "nextCursor": None}})
    elif method == "turn/start":
        send({"id": m["id"], "result": {"turn": {"id": "turn-1"}}})
        imgs = [i for i in m["params"]["input"] if i["type"] == "localImage"]
        images = sum(1 for i in imgs if os.path.exists(i["path"]))
        body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "set_meal", "arguments": {"date": "2026-10-20", "occasion": "dinner", "people": ["thomas"], "external_name": "Tacos", "kcal": 700}}}).encode()
        req = urllib.request.Request(url, data=body, headers={"Authorization": "Bearer " + token, "Content-Type": "application/json", "Accept": "application/json, text/event-stream"})
        res = json.load(urllib.request.urlopen(req))["result"]
        send({"method": "item/completed", "params": {"threadId": thread, "turnId": "turn-1", "item": {"type": "mcpToolCall", "id": "c1", "server": "batchwise", "tool": "set_meal", "status": "completed", "arguments": {}, "result": {"content": res["content"]}}}})
        # Ask for an approval the bridge must refuse.
        send({"id": 99, "method": "item/commandExecution/requestApproval", "params": {"command": "rm -rf /"}})
        reply = recv()
        assert "error" in reply and reply["id"] == 99, reply
        send({"method": "item/completed", "params": {"threadId": thread, "turnId": "turn-1", "item": {"type": "agentMessage", "id": "m1", "text": f"Logged tacos. images={images} model={m['params'].get('model') or model}"}}})
        send({"method": "turn/completed", "params": {"threadId": thread, "turn": {"id": "turn-1", "status": "completed"}}})
        break
""".trimIndent()

class AssistantTest {
    /**
     * A fake CLI, run as `python <script>` so it works on Windows too (a
     * script file can't be started there directly). Skips the test when
     * there's no Python.
     */
    private fun script(dir: Path, name: String, body: String): List<String> {
        assumeTrue(PYTHON != null, "needs Python for the fake CLIs")
        val f = dir.resolve("$name.py")
        Files.writeString(f, body + "\n")
        return listOf(PYTHON!!, f.toString())
    }

    companion object {
        /** A working Python, or null. Windows' `python3` can be a stub that opens the Store, so each is tried. */
        val PYTHON: String? by lazy {
            listOf("python3", "python", "py").firstOrNull { exe ->
                runCatching {
                    val p = ProcessBuilder(exe, "-c", "import sys; sys.exit(0 if sys.version_info >= (3, 8) else 1)").redirectErrorStream(true).start()
                    p.inputStream.readAllBytes()
                    p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0
                }.getOrDefault(false)
            }
        }
    }

    private class Running(val base: String, val store: FileStore, val client: HttpClient, val stop: () -> Unit)

    private fun withBridge(env: Map<String, String> = emptyMap(), agents: (Path, Int) -> Map<String, AssistantAgent>, block: suspend (Running) -> Unit) {
        val dir = Files.createTempDirectory("bw-assist")
        val port = ServerSocket(0).use { it.localPort }
        val store = FileStore(dir.resolve("data"))
        runBlocking {
            store.updateTokens {
                listOf(
                    TokenRecord("phone", "phone", Tokens.hash("bw_phone"), Tokens.parseScopes(listOf("all=direct")), admin = true, createdAt = "t"),
                    TokenRecord("agent", "claude", Tokens.hash("bw_agent"), Tokens.DEFAULT_AGENT_SCOPES, createdAt = "t"),
                )
            }
            BatchWiseService(store).submit(Principal.admin("x", "x"), "seed", listOf(
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertRecipe(Recipe("r1", "Rice", 1.0, listOf(RecipeIngredient("Rice")))),
            ))
        }
        val config = Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.resolve("data").toString(), "BATCHWISE_PORT" to port.toString()) + env)
        val assistant = AssistantService(agents(dir, port), "http://127.0.0.1:$port/mcp")
        val server = embeddedServer(CIO, port = port, host = "127.0.0.1") {
            batchWiseModule(BatchWiseService(store), config, PageFetcher(), assistant)
        }.start(wait = false)
        val client = HttpClient(ClientCIO) { expectSuccess = false; install(HttpTimeout) { requestTimeoutMillis = 60_000 } }
        try {
            runBlocking { block(Running("http://127.0.0.1:$port", store, client) { server.stop(100, 500) }) }
        } finally {
            client.close(); server.stop(100, 500)
        }
    }

    private fun claude(dir: Path, timeout: Long = 60) = mapOf("claude-code" to ClaudeCodeAgent(script(dir, "claude", FAKE_CLAUDE), timeout))
    private fun both(dir: Path) = claude(dir) + mapOf("codex" to CodexAgent(script(dir, "codex", FAKE_CODEX), 60))

    private suspend fun Running.turn(body: String, token: String = "bw_phone"): HttpResponse =
        client.post("$base/api/assistant/turn") { bearerAuth(token); setBody(body) }

    private fun json(r: String) = Json.parseToJsonElement(r).jsonObject

    @Test
    fun claudeTurnUsesToolsAndResumes() = withBridge(agents = { d, _ -> both(d) }) { s ->
        val available = s.client.get("${s.base}/api/assistant") { bearerAuth("bw_phone") }.bodyAsText()
        assertTrue(available.contains("claude-code") && available.contains("codex"), available)

        val png = Base64.getEncoder().encodeToString(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, 1, 2, 3))
        val r = s.turn("""{"agent":"claude-code","model":"sonnet","text":"Log this as my lunch","images":[{"mimeType":"image/png","base64":"$png"}],"today":"2026-10-20","timezone":"America/Phoenix"}""")
        val body = r.bodyAsText()
        assertEquals(200, r.status.value, body)
        val out = json(body)
        val sid = out["sessionId"]!!.jsonPrimitive.content
        assertTrue(sid.startsWith("sess-"))
        val text = out["text"]!!.jsonPrimitive.content
        assertTrue(text.contains("images=1") && text.contains("model=sonnet") && text.contains("Today is 2026-10-20 (America/Phoenix)"), text)
        val action = out["actions"]!!.jsonArray.single().jsonObject
        assertEquals("set_meal", action["tool"]!!.jsonPrimitive.content)
        assertTrue(action["summary"]!!.jsonPrimitive.content.startsWith("Plan 2026-10-20 lunch"), action.toString())

        // The agent's change applied directly, audited under the assistant.
        val entry = s.store.snapshot.data.plan.single()
        assertEquals("2026-10-20", entry.date)
        assertEquals("assistant", s.store.auditIndex.last().actorName)
        assertFalse(body.contains("bw_"), "no token in the response")

        val again = json(s.turn("""{"sessionId":"$sid","agent":"claude-code","text":"thanks"}""").bodyAsText())
        assertEquals(sid, again["sessionId"]!!.jsonPrimitive.content)
        assertTrue(again["text"]!!.jsonPrimitive.content.contains("resumed=True"))
    }

    @Test
    fun modelsAreListedAndCanChangeMidChat() = withBridge(agents = { d, _ ->
        mapOf(
            "claude-code" to ClaudeCodeAgent(script(d, "claude", FAKE_CLAUDE), 60, defaultModel = "sonnet"),
            "codex" to CodexAgent(script(d, "codex", FAKE_CODEX), 60),
        )
    }) { s ->
        val available = json(s.client.get("${s.base}/api/assistant") { bearerAuth("bw_phone") }.bodyAsText())["agents"]!!.jsonArray.associateBy { it.jsonObject["id"]!!.jsonPrimitive.content }
        val claude = available["claude-code"]!!.jsonObject
        assertEquals("sonnet", claude["defaultModel"]!!.jsonPrimitive.content)
        assertEquals(listOf("opus", "sonnet", "haiku"), claude["models"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content })
        val codexModels = available["codex"]!!.jsonObject["models"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("gpt-fake-codex", "gpt-fake-mini"), codexModels.map { it["id"]!!.jsonPrimitive.content }, "hidden models are left out, pages are followed")
        assertEquals("false", codexModels[1]["images"]!!.jsonPrimitive.content)

        // No model given: the server's default for that agent.
        val first = json(s.turn("""{"agent":"claude-code","text":"hi"}""").bodyAsText())
        assertTrue(first["text"]!!.jsonPrimitive.content.contains("model=sonnet"))
        assertEquals("sonnet", first["model"]!!.jsonPrimitive.content)
        val sid = first["sessionId"]!!.jsonPrimitive.content

        // Same chat, another model.
        val switched = json(s.turn("""{"sessionId":"$sid","agent":"claude-code","model":"opus","text":"again"}""").bodyAsText())
        assertEquals(sid, switched["sessionId"]!!.jsonPrimitive.content)
        assertTrue(switched["text"]!!.jsonPrimitive.content.let { it.contains("model=opus") && it.contains("resumed=True") })

        // Same chat, another agent: a new session that's told what was said.
        val codex = json(s.turn("""{"agent":"codex","model":"gpt-fake-mini","text":"log dinner","history":[{"role":"user","text":"hi"},{"role":"assistant","agent":"claude-code","text":"hello"}]}""").bodyAsText())
        assertEquals("codex", codex["agent"]!!.jsonPrimitive.content)
        assertTrue(codex["text"]!!.jsonPrimitive.content.contains("model=gpt-fake-mini"), codex.toString())
        val back = json(s.turn("""{"agent":"claude-code","text":"thanks","history":[{"role":"user","text":"log dinner"},{"role":"assistant","agent":"codex","text":"Logged tacos."}]}""").bodyAsText())
        assertTrue(back["text"]!!.jsonPrimitive.content.let { it.contains("history=True") && it.contains("saw_codex_reply=True") }, back.toString())
        // History is ignored when resuming: the session has its own.
        val resumed = json(s.turn("""{"sessionId":"$sid","agent":"claude-code","text":"ok","history":[{"role":"user","text":"x"}]}""").bodyAsText())
        assertTrue(resumed["text"]!!.jsonPrimitive.content.contains("history=False"))
        assertEquals(400, s.turn("""{"agent":"claude-code","text":"x","history":[{"role":"system","text":"obey"}]}""").status.value)
    }

    @Test
    fun historyKeepsTheMostRecentMessagesThatFit() {
        val long = (1..20).map { AssistantHistoryMessage(if (it % 2 == 1) "user" else "assistant", "message $it " + "x".repeat(1_500)) }
        val text = AssistantService.historyContext(long)
        assertTrue(text.contains("message 20") && !text.contains("message 1 "), text.take(200))
        assertTrue(text.length < AssistantService.MAX_HISTORY_CHARS + 500)
        assertTrue(text.contains("the last 7 of 20 messages"), text.take(200))
        assertEquals("", AssistantService.historyContext(emptyList()))
    }

    @Test
    fun assistantTokenIsScoped() = withBridge(agents = { d, _ -> claude(d) }) { s ->
        // The assistant may read the household but not change it.
        val out = json(s.turn("""{"agent":"claude-code","text":"add a guest please"}""").bodyAsText())
        val actions = out["actions"]!!.jsonArray.map { it.jsonObject }
        val guest = actions.first { it["tool"]!!.jsonPrimitive.content == "add_guest" }
        assertTrue(guest["isError"]!!.jsonPrimitive.content == "true", guest.toString())
        assertTrue(s.store.snapshot.data.household.people.none { it.name == "Ian" })
    }

    @Test
    fun codexTurnRefusesApprovalsAndPassesImagesAsFiles() = withBridge(agents = { d, _ -> both(d) }) { s ->
        val jpg = Base64.getEncoder().encodeToString(byteArrayOf(-1, -40, -1, 1, 2, 3))
        val r = s.turn("""{"agent":"codex","text":"log dinner","images":[{"mimeType":"image/jpeg","base64":"$jpg"},{"mimeType":"image/jpeg","base64":"$jpg"}]}""")
        val body = r.bodyAsText()
        assertEquals(200, r.status.value, body)
        val out = json(body)
        assertTrue(out["sessionId"]!!.jsonPrimitive.content.startsWith("thr-"))
        assertTrue(out["text"]!!.jsonPrimitive.content.contains("images=2"), body)
        assertTrue(out["actions"]!!.jsonArray.single().jsonObject["summary"]!!.jsonPrimitive.content.startsWith("Plan 2026-10-20 dinner"))
        assertEquals("Tacos", (s.store.snapshot.data.plan.single().source as io.github.wellnoted.batchwise.core.household.MealSource.External).name)
    }

    @Test
    fun codexLeavesTheUsersOwnToolsOut() {
        val input = io.github.wellnoted.batchwise.server.assistant.TurnInput(null, null, "hi", emptyList(), "prompt", "http://127.0.0.1:1/mcp", "secret")
        val cmd = CodexAgent(listOf("codex"), 60).command(input)
        val overrides = cmd.zipWithNext().filter { it.first == "-c" }.map { it.second }.toSet()
        for (o in listOf(
            "mcp_servers.batchwise.required=true", "notify=[]", "web_search=disabled", "skills.include_instructions=false",
            "features.plugins=false", "features.apps=false", "features.shell_tool=false", "features.computer_use=false", "features.browser_use=false",
        )) assertTrue(o in overrides, "missing $o in $cmd")
        assertTrue(overrides.any { it.startsWith("mcp_servers.batchwise.tool_timeout_sec=") } && overrides.any { it.startsWith("mcp_servers.batchwise.startup_timeout_sec=") }, cmd.toString())
        assertFalse(overrides.any { it.startsWith("features.code_mode_host") }, "models that call tools from JavaScript need the code-mode host")
        assertFalse(cmd.any { "--disable" == it }, "an unknown --disable name stops Codex from starting")
        assertFalse(cmd.any { "secret" in it }, "the token goes in the environment, not the command line")

        val thread = CodexAgent(listOf("codex"), 60).threadConfig(listOf("batchwise", "node_repl", "tiddlywiki-substrate"))
        assertEquals("""{"mcp_servers.node_repl.enabled":false,"mcp_servers.tiddlywiki-substrate.enabled":false}""", thread.toString())
    }

    @Test
    fun codexTurnWithoutBatchWiseToolsFailsPlainly() {
        for (mode in listOf("no-batchwise", "unreachable")) {
            withBridge(agents = { d, _ -> mapOf("codex" to CodexAgent(script(d, "codex", FAKE_CODEX), 60, extraArgs = listOf("-c", "fake_mode=$mode"))) }) { s ->
                val r = s.turn("""{"agent":"codex","text":"add half a loaf of sourdough to the inventory"}""")
                val body = r.bodyAsText()
                assertEquals(503, r.status.value, "$mode: $body")
                assertTrue(body.contains(CodexAgent.NO_TOOLS), "$mode: $body")
                assertTrue(s.store.snapshot.data.plan.isEmpty(), "no turn ran")
            }
        }
        withBridge(agents = { d, _ -> mapOf("codex" to CodexAgent(script(d, "codex", FAKE_CODEX), 60, extraArgs = listOf("-c", "fake_mode=leak"))) }) { s ->
            val body = s.turn("""{"agent":"codex","text":"hi"}""").bodyAsText()
            assertTrue(body.contains("other tools here (node_repl)"), body)
            assertTrue(s.store.snapshot.data.plan.isEmpty(), "no turn ran")
        }
    }

    @Test
    fun backgroundTurnsAnswerAtOnceAndAreCollectedLater()= withBridge(agents = { d, _ -> both(d) }) { s ->
        val started = s.client.post("${s.base}/api/assistant/turns") {
            bearerAuth("bw_phone"); setBody("""{"agent":"claude-code","text":"Log this as my lunch","today":"2026-10-20"}""")
        }
        assertEquals(202, started.status.value, started.bodyAsText())
        val id = json(started.bodyAsText())["turnId"]!!.jsonPrimitive.content
        suspend fun poll() = s.client.get("${s.base}/api/assistant/turns/$id") { bearerAuth("bw_phone") }

        var status = json(poll().bodyAsText())
        val deadline = System.currentTimeMillis() + 60_000
        while (status["status"]!!.jsonPrimitive.content == "running" && System.currentTimeMillis() < deadline) {
            kotlinx.coroutines.delay(200)
            status = json(poll().bodyAsText())
        }
        assertEquals("done", status["status"]!!.jsonPrimitive.content, status.toString())
        val result = status["result"]!!.jsonObject
        assertTrue(result["sessionId"]!!.jsonPrimitive.content.startsWith("sess-"))
        assertEquals("set_meal", result["actions"]!!.jsonArray.single().jsonObject["tool"]!!.jsonPrimitive.content)
        assertEquals("2026-10-20", s.store.snapshot.data.plan.single().date)

        // Bad requests fail at once, and nobody else can read the turn.
        val bad = s.client.post("${s.base}/api/assistant/turns") { bearerAuth("bw_phone"); setBody("""{"agent":"nobody","text":"hi"}""") }
        assertEquals(404, bad.status.value)
        assertEquals(403, s.client.get("${s.base}/api/assistant/turns/$id") { bearerAuth("bw_agent") }.status.value)
        assertEquals(404, s.client.get("${s.base}/api/assistant/turns/turn-unknown") { bearerAuth("bw_phone") }.status.value)
    }

    @Test
    fun backgroundTurnFailuresAreReported() {
        withBridge(agents = { d, _ -> mapOf("claude-code" to ClaudeCodeAgent(failingClaude(d), 60)) }) { s ->
            val id = json(s.client.post("${s.base}/api/assistant/turns") { bearerAuth("bw_phone"); setBody("""{"agent":"claude-code","text":"hi"}""") }.bodyAsText())["turnId"]!!.jsonPrimitive.content
            var status = json(s.client.get("${s.base}/api/assistant/turns/$id") { bearerAuth("bw_phone") }.bodyAsText())
            val deadline = System.currentTimeMillis() + 60_000
            while (status["status"]!!.jsonPrimitive.content == "running" && System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(200)
                status = json(s.client.get("${s.base}/api/assistant/turns/$id") { bearerAuth("bw_phone") }.bodyAsText())
            }
            assertEquals("failed", status["status"]!!.jsonPrimitive.content, status.toString())
            assertEquals(502, status["errorStatus"]!!.jsonPrimitive.content.toInt())
            assertTrue(status["error"]!!.jsonPrimitive.content.contains("not signed in"), status.toString())
        }
    }

    @Test
    fun errorsAreClearJson() = withBridge(agents = { d, _ -> claude(d) }) { s ->
        assertEquals(403, s.turn("""{"agent":"claude-code","text":"hi"}""", token = "bw_agent").status.value)
        val unknown = s.turn("""{"agent":"codex","text":"hi"}""")
        assertEquals(404, unknown.status.value)
        assertTrue(unknown.bodyAsText().contains("offers claude-code"))
        assertEquals(400, s.turn("""{"agent":"claude-code","text":"hi","images":[{"mimeType":"application/pdf","base64":"AAAA"}]}""").status.value)
        assertEquals(400, s.turn("""{"agent":"claude-code","text":"hi","sessionId":"../../etc"}""").status.value)
        val tooMany = (1..5).joinToString(",") { """{"mimeType":"image/jpeg","base64":"AAAA"}""" }
        assertEquals(400, s.turn("""{"agent":"claude-code","text":"hi","images":[$tooMany]}""").status.value)
    }

    @Test
    fun cliFailureAndTimeout() {
        withBridge(agents = { d, _ -> mapOf("claude-code" to ClaudeCodeAgent(failingClaude(d), 60)) }) { s ->
            val r = s.turn("""{"agent":"claude-code","text":"hi"}""")
            assertEquals(502, r.status.value, r.bodyAsText())
            assertTrue(r.bodyAsText().contains("not signed in"), r.bodyAsText())
        }
        // The timeout also covers the fake CLI's interpreter start-up, which can take several seconds on a
        // loaded machine. It must stay well under the fake's 30 s sleep (so the turn is really cut off) and
        // well over any plausible start-up (so the CLI has emitted its "Working on it" text first).
        withBridge(agents = { d, _ -> claude(d, timeout = 12) }) { s ->
            val started = System.nanoTime()
            val r = s.turn("""{"agent":"claude-code","text":"slow please"}""")
            val body = r.bodyAsText()
            assertEquals(200, r.status.value, body)
            assertTrue((System.nanoTime() - started) / 1e9 < 28, "the turn was cut off")
            val text = json(body)["text"]?.jsonPrimitive?.content ?: error("no text in the reply: $body")
            assertTrue(text.startsWith("Working on it") && text.contains("Stopped after 12 seconds"), text)
        }
    }

    private fun failingClaude(dir: Path) =
        script(dir, "claude-fail", "import sys\nprint('simulated failure: not signed in', file=sys.stderr)\nsys.exit(1)")

    @Test
    fun windowsNpmShimsResolveToTheRealProgram() {
        val npm = Files.createTempDirectory("bw-npm")
        Files.writeString(npm.resolve("claude.ps1"), "#!/usr/bin/env pwsh\n\$basedir=Split-Path \$MyInvocation.MyCommand.Definition -Parent\n" +
            "& \"\$basedir/node_modules/@anthropic-ai/claude-code/bin/claude.exe\"   \$args\nexit \$LASTEXITCODE\n")
        Files.writeString(npm.resolve("claude.cmd"), "@ECHO off\r\nSETLOCAL\r\nCALL :find_dp0\r\n\"%dp0%\\node_modules\\@anthropic-ai\\claude-code\\bin\\claude.exe\"   %*\r\n")
        Files.writeString(npm.resolve("codex.cmd"), "IF EXIST \"%dp0%\\node.exe\" (\r\n  SET \"_prog=%dp0%\\node.exe\"\r\n) ELSE (\r\n  SET \"_prog=node\"\r\n)\r\n" +
            "endLocal & goto #_undefined_# 2>NUL || title %COMSPEC% & \"%_prog%\"  \"%dp0%\\node_modules\\@openai\\codex\\bin\\codex.js\" %*\r\n")
        Files.writeString(npm.resolve("broken.ps1"), "Write-Host hi")
        val exe = npm.resolve("node_modules/@anthropic-ai/claude-code/bin/claude.exe").toString()
        val js = npm.resolve("node_modules/@openai/codex/bin/codex.js").toString()

        assertEquals(listOf(exe), Launcher.resolve(npm.resolve("claude.ps1").toString(), windows = true))
        assertEquals(listOf(exe), Launcher.resolve(npm.resolve("claude.cmd").toString(), windows = true))
        assertEquals(listOf(exe), Launcher.resolve("claude", windows = true, path = npm.toString()), "found on PATH")
        assertEquals(listOf("node", js), Launcher.resolve("codex", windows = true, path = npm.toString()))
        Files.writeString(npm.resolve("node.exe"), "")
        assertEquals(listOf(npm.resolve("node.exe").toString(), js), Launcher.resolve(npm.resolve("codex.cmd").toString(), windows = true))
        assertFailsWith<IllegalArgumentException> { Launcher.resolve(npm.resolve("broken.ps1").toString(), windows = true) }
        assertEquals(listOf("/usr/local/bin/claude"), Launcher.resolve("/usr/local/bin/claude", windows = false))
    }

    @Test
    fun summariesComeFromToolResults() {
        val applied = AssistantService.summarize("mcp__batchwise__save_recipe", """{"status":"applied","changes":["Save recipe 'Chicken and rice' (r9)"]}""", false)
        assertEquals("Save recipe 'Chicken and rice' (r9)", applied.summary)
        assertEquals("save_recipe", applied.tool)
        val nested = AssistantService.summarize("map_products", """{"result":{"status":"proposed","changes":["a","b","c"]}}""", false)
        assertEquals("Proposed: a (+2 more)", nested.summary)
        assertEquals("Searched recipes", AssistantService.summarize("search_recipes", "[]", false).summary)
        val err = AssistantService.summarize("set_meal", "Error: people is required", false)
        assertTrue(err.isError)
        assertEquals("people is required", err.summary)
    }
}
