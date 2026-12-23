"""Exercise the debug app against an ephemeral HTTPS fixture on a disposable AVD.

The fixture picks each answer from what the request says, never from its position,
because the app retries, repairs and sends the requests of a round in parallel.
`--self-test` checks that recognition without a device.
"""

import collections
import json
import os
import re
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import traceback
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PACKAGE = "io.mirofish.pocket"
KEY = "sk-smoke-7d41c0aa-temporary"
NAMES = ["乘客", "居民", "运营方"]
QUOTE = "社区拟试行夜间公交"

# A distinctive part of the system prompt of every step the app can ask for.
STEPS = {
    "quick": "以中文进行多角色场景推演",
    "actors": "抽取恰好",
    "ontology": "设计图谱本体",
    "chunk": "按本体抽取关系",
    "schedule": "制定仿真日程",
    "both": "仅扮演指定角色",
    "micro": "在短动态平台决策",
    "forum": "论坛动作 forumType",
    "outline": "规划恰好三节",
    "section": "不要复述前文",
    "toolInterview": "作为指定角色接受采访",
    "interview": "以指定角色第一人称回答采访问题",
    "optimize": "改写采访问题",
    "analyst": "作为报告分析师直接回答问题",
}
PROBE = "只回复一个字：好"
LIMITS = {"actors": 4800, "both": 1500, "section": 1024}


class Fixture:
    def __init__(self):
        self.lock = threading.Lock()
        self.seen = collections.Counter()
        self.log = []
        self.errors = []
        self.active = collections.Counter()
        self.peak = collections.Counter()

    def respond(self, path, authorization, data):
        """Returns (status, body, delay in seconds, redirect location)."""
        key = ("?", "?", "", 0)
        try:
            assert authorization == "Bearer " + KEY, "key missing from the header"
            assert KEY not in path + json.dumps(data), "key outside the header"
            if data is None:
                assert path == "/v1/models", path
                with self.lock:
                    self.seen["quick", "models", "", 0] += 1
                return 200, {"data": [{"id": "test2"}, {"id": "test"}]}, 0, None
            assert path == "/v1/chat/completions", path
            assert data["model"] in ("test", "test2", "redirect"), data["model"]
            key, context = identify(data["messages"])
            with self.lock:
                self.seen[key] += 1
                number = self.seen[key]
            if key[1] == "probe" and data["model"] == "redirect":
                return 302, {}, 0, "/leak"
            if key[1] in LIMITS:
                assert data["max_tokens"] == LIMITS[key[1]], data["max_tokens"]
            status, reply, delay = answer(key, number, context, data["messages"])
            self.log.append((*key, data["model"], status))
            if status != 200:
                return status, {"error": {"message": reply}}, delay, None
            if not isinstance(reply, str):
                reply = json.dumps(reply, ensure_ascii=False)
            return 200, {"choices": [{"message": {"content": reply}}]}, delay, None
        except Exception:
            self.errors.append(
                f"{path} {key}\n{traceback.format_exc()}{json.dumps(data, ensure_ascii=False)[:3000]}"
            )
            self.log.append((*key, "", 500))
            return 500, {"error": {"message": "fixture rejected the request"}}, 0, None


def identify(messages):
    """(project title, step, actor or section, round) and the request's data."""
    system, last = messages[0]["content"], messages[-1]["content"]
    if last == PROBE:
        return ("quick", "probe", "", 0), None
    found = [step for step, marker in STEPS.items() if marker in system]
    assert len(found) == 1, f"unrecognised request: {found}"
    step = found[0]
    if step == "quick":
        turn = re.match(r"第 (\d+) 轮", last)
        kind = (
            "角色"
            if last.startswith("根据资料提取")
            else "总结"
            if last.startswith("生成总结报告")
            else "追问"
        )
        if "拒绝这份资料" in last:
            kind = "拒绝"
        return ("quick", step, "" if turn else kind, int(turn[1]) if turn else 0), None
    context = json.loads(messages[1]["content"])
    actor = context["指定角色"]["name"] if "指定角色" in context else ""
    if step == "section":
        actor = context["当前章节"]["title"]
    round_number = context["轮次"] if step in ("both", "micro", "forum") else 0
    return (context["议题"], step, actor, round_number), context


def answer(key, number, context, messages):
    """(status, reply or error text, delay)."""
    title, step, name, turn = key
    if step == "probe":
        return 200, "好", 0
    if step == "quick":
        if name == "拒绝":
            return 400, "bad request", 0
        if name == "角色" and number == 1:
            return 429, "rate limit", 0
        if name == "追问":
            assert messages[-2]["content"] == "quick-总结", "conversation lost"
            return 200, "quick-answer", 0
        return 200, f"quick-第{turn}轮" if turn else "quick-" + name, 0
    if step == "actors":
        return 200, actors(), 1.5
    if step in ("both", "micro", "forum"):
        rows = context["公开记录"]
        # Nothing said in this round is visible to the others in it.
        assert all(row["轮次"] < turn for row in rows), rows
        assert all(e["轮次"] < turn for e in context["我的关系"] if "轮次" in e)
        assert all(e["起始轮次"] < turn for e in context["我的关系"])
    if step == "outline":
        assert "private" not in messages[1]["content"]
        assert "secret-" not in messages[1]["content"]
        ids = [row["编号"] for row in context["公开记录"]]
        assert ids == ([1, 2, 4, 7, 8] if title == "高级" else list(range(1, 10))), ids
        return 200, {"sections": [{"title": n, "query": n} for n in NAMES]}, 0
    return {
        "主线": main_line,
        "双平台": two_networks,
        "高级": advanced,
        "重启续跑": restart,
        "自动续跑": revive,
    }[title](step, name, turn, number, context, messages)


def actors():
    fact = {"from": "社区", "relation": "试行", "to": "夜间公交"}
    return {
        "facts": [
            dict(fact, toKind="交通", quote=QUOTE),
            {"from": "社区", "relation": "缺失", "to": "河道", "quote": "社区河道"},
        ],
        # A repeated and a surplus actor, which the app has to drop.
        "actors": [
            {
                "name": n,
                "goal": "goal",
                "target": NAMES[(i + 1) % 3] if i else "",
                "relation": "合作",
            }
            for i, n in enumerate([NAMES[0], *NAMES, "多余角色"])
        ],
    }


def main_line(step, name, turn, number, context, messages):
    if step == "interview":
        assert name == NAMES[1]
        assert [e["编号"] for e in context["个人记忆"]] == [2, 5, 8]
        assert context["我的关系"] == []
        assert all(e["备忘"] == "private1" for e in context["个人记忆"])
        return 200, "actor-answer", 0
    if step == "section":
        assert "private" not in messages[1]["content"]
        assert len(context["前文摘要"]) == NAMES.index(name)
        assert context["命中数量"] == 3
        assert any(e["origin"] == "模拟行动" for e in context["图谱证据"])
        assert len(context["全局统计"]) == 3
        assert context["相似记录"][0]["角色"] == context["当前章节"]["query"]
        if name == NAMES[0]:
            found = context["补查结果"]
            if not found:
                return 200, {"tool": "记录", "query": "居民"}, 0
            if len(found) == 1:
                assert found[0]["results"][0]["角色"] == "居民"
                return 200, {"tool": "图谱", "query": "乘客"}, 0
            assert found[1]["results"]
            assert "如需补查" not in messages[0]["content"]
        # The second section repeats the first; the third cites a record that does not exist.
        return 200, "native-report #999" if name == NAMES[2] else "首轮记录 #1", 0
    assert step == "both", step
    actor, before, rows = NAMES.index(name), turn - 1, context["公开记录"]
    assert [e["备忘"] for e in context["个人记忆"]] == [f"private{actor}"] * before
    if actor == 0:
        assert context["指定角色"]["goal"] == "保障通勤"
    if before:
        assert context["外部事件"][0]["text"] == "增加班次"
    if before == 2 and actor < 2:
        link = context["我的关系"][0]
        assert link["状态"] == ["mute", "follow"][actor]
        assert link["ref"] == actor + 2
        assert link["起始轮次"] == 2
    if before == 2 and actor == 0:
        # The muted actor's posts are gone.
        assert len(rows) == 4 and all(row["角色"] != NAMES[1] for row in rows), rows
    else:
        assert len(rows) == before * 3, rows
    if before == 2 and actor == 1:
        assert rows[0]["角色"] == NAMES[2]
        first = next(row for row in rows if row["编号"] == 1)
        assert first["论坛得票"] == 1 and first["传播分"] == 2
    # One actor of the first round stays unreachable until the retries run out.
    if turn == 1 and actor == 2 and number <= 4:
        return 503, "overloaded", 0
    decisions = [
        ["post"] * 3,
        ["mute", "follow", "repost"],
        ["unmute", "unfollow", "post"],
    ]
    reply = {
        "action": "action",
        "forum": "post",
        "reply": int(before > 0 and actor > 0),
        "type": decisions[before][actor],
        "ref": [2, 3, 1][actor] if before else 0,
        "vote": int(before == 1 and actor == 2),
        "memory": f"private{actor}",
    }
    # Slow enough to overlap, and to click "pause after this round" in time.
    return 200, reply, (1.5 if number > 1 else 1) if turn == 1 else 0.3


def two_networks(step, name, turn, number, context, messages):
    if step == "section":
        assert "secret-" not in messages[1]["content"]
        return 200, "split-" + name, 0
    assert step in ("micro", "forum"), step
    channel = "短动态" if step == "micro" else "论坛"
    assert context["平台"] == channel
    rows = context["公开记录"]
    assert len(rows) == (turn - 1) * 3, rows
    for row in rows:
        assert ("论坛" in row) == (step == "forum"), row
        assert ("动态" in row) == (step == "micro"), row
    assert all(e["备忘"] == "secret-" + channel for e in context["个人记忆"])
    if step == "forum" and turn == 1 and name == NAMES[2] and number <= 4:
        return 503, "overloaded", 0
    if step == "forum" and turn == 2 and name == NAMES[0] and number == 1:
        return 429, "rate limit", 0
    text = f"{channel}-r{turn}-{name}"
    if step == "micro":
        # Too long: shortened, not fatal.
        if turn == 2 and name == NAMES[2]:
            text = "长" * 400
        reply = {"type": "post", "action": text}
    else:
        reply = {"forumType": "post", "forum": text, "reply": 0, "vote": 0}
        # A reply to a record that does not exist: dropped, not fatal.
        if turn == 3 and name == NAMES[1]:
            reply["reply"] = 999
    return 200, dict(reply, memory="secret-" + channel), 1 if turn == 1 else 0.1


def advanced(step, name, turn, number, context, messages):
    relation = {"fromKind": "组织", "relation": "开通", "toKind": "交通"}
    if step == "ontology":
        aliases = [{"name": "夜间公交", "names": ["夜班车", "虚构别称"]}]
        return 200, {"types": ["组织", "交通"], "edges": [relation], "aliases": aliases}, 0
    if step == "chunk":
        assert len(context["资料"]) <= 4181
        quote = "社区开通夜间公交"
        if quote not in context["资料"]:
            return 200, {"facts": []}, 0
        facts = [
            dict(relation, **{"from": "社区", "to": "夜间公交", "quote": quote}),
            dict(relation, **{"from": "社区", "to": "机场", "quote": "社区开通机场"}),
        ]
        return 200, {"facts": facts}, 0
    if step == "schedule":
        profiles = [
            {
                "name": n,
                "bio": "样例小传",
                "stance": "观察",
                "start": 0,
                "end": 0,
                "micro": 100 if i == 0 else 0,
                "forum": 100 if i == 1 else 0,
                "delay": 10,
                "influence": 1,
            }
            for i, n in enumerate(NAMES)
        ]
        events = [{"round": 2, "text": "增加站点"}]
        return 200, {"profiles": profiles, "topics": ["交通"], "events": events}, 0
    if step in ("micro", "forum"):
        actor = int(step == "forum")
        assert name == NAMES[actor]
        assert len(context["外部事件"]) == int(turn > 1)
        hour = 8 + (turn - 1) * (3 if actor else 1)
        assert context["模拟时间"] == f"第1天 {hour:02d}:10", context["模拟时间"]
        if not actor:
            return 200, {"type": "post", "action": "夜间公交", "memory": "仅动态"}, 0
        reply = {
            "forumType": "search" if turn == 2 else "post",
            "forum": "夜班车",
            "reply": 0,
            "memory": "仅论坛",
            "query": "社区",
        }
        return 200, reply, 0
    if step == "section":
        if name == NAMES[0]:
            found = context["补查结果"]
            if not found:
                return 200, {"tool": "全景", "query": "夜班车"}, 0
            if len(found) == 1:
                matches = found[0]["results"][0]["匹配关系"]
                assert any(x.get("to") == "夜间公交" for x in matches)
                queries = ["乘客", "居民"]
                return 200, {"tool": "洞察", "query": "通勤", "queries": queries}, 0
            if len(found) == 2:
                assert found[1]["count"] >= 2
                return 200, {"tool": "原文", "query": "夜班车"}, 0
            if len(found) == 3:
                assert found[2]["count"] >= 1
                return 200, {"tool": "采访", "actor": "居民", "query": "乘车经历？"}, 0
            assert found[3]["results"][0]["回答"] == "受访者回答"
        return 200, f"advanced-{name} #1", 0
    if step == "toolInterview":
        assert name == "居民"
        return 200, "受访者回答", 0
    if step == "optimize":
        assert context["原问题"] == "为什么"
        return 200, "可以举例说明吗", 0
    if step == "interview":
        assert context["问题"] == "可以举例说明吗"
        return 200, "batch-" + name, 0
    assert step == "analyst", step
    assert context["问题"] == "再查"
    # The analyst never sees the actors' private interviews.
    assert "batch-" not in messages[1]["content"]
    found = context["补查结果"]
    if not found:
        return 200, {"tool": "图谱", "query": "夜间公交"}, 0
    if len(found) == 1:
        assert found[0]["count"] > 0
        return 200, {"tool": "记录", "query": "乘客"}, 0
    return 200, "查证完成", 0


def revive(step, name, turn, number, context, messages):
    # The process ends twice during round 2: with the instrumentation, then under the running service.
    return restart(step, name, turn, max(1, number - 1), context, messages)


def restart(step, name, turn, number, context, messages):
    if step == "section":
        return 200, "restart-" + name, 0
    assert step == "both", step
    assert len(context["公开记录"]) == (turn - 1) * 3
    reply = {"action": f"r{turn}-{name}", "forum": "post", "type": "post"}
    # The first attempt at round 2 is still unanswered when the app is killed.
    delay = 60 if turn == 2 and number == 1 else 0
    return 200, dict(reply, ref=0, vote=0, reply=0, memory="note"), delay


def expected():
    """How often each request must have been made over the whole run."""
    counts = collections.Counter()

    def add(title, step, actor="", turn=0, times=1):
        counts[title, step, actor, turn] += times

    add("quick", "probe", times=2)
    add("quick", "models")
    add("quick", "quick", "角色", times=2)  # 429, then the answer
    for turn in (1, 2, 3):
        add("quick", "quick", turn=turn)
    for kind in ("总结", "拒绝", "追问"):
        add("quick", "quick", kind)
    for title in ("主线", "双平台", "高级", "重启续跑", "自动续跑"):
        add(title, "actors")
        add(title, "outline")
        for name in NAMES:
            add(title, "section", name)
    for turn in (1, 2, 3):
        for name in NAMES:
            add("主线", "both", name, turn)
            add("双平台", "micro", name, turn)
            add("双平台", "forum", name, turn)
            add("重启续跑", "both", name, turn, 2 if turn == 2 else 1)
            add("自动续跑", "both", name, turn, 3 if turn == 2 else 1)
        add("高级", "micro", NAMES[0], turn)
        add("高级", "forum", NAMES[1], turn)
    # Four failed attempts, then only the missing actor again.
    add("主线", "both", NAMES[2], 1, 4)
    add("双平台", "forum", NAMES[2], 1, 4)
    add("双平台", "forum", NAMES[0], 2)  # 429
    add("主线", "section", NAMES[0], times=2)  # two tools
    add("高级", "section", NAMES[0], times=4)  # four tools
    add("主线", "interview", NAMES[1])
    add("高级", "ontology")
    add("高级", "chunk", times=2)
    add("高级", "schedule")
    add("高级", "toolInterview", NAMES[1])
    add("高级", "optimize")
    add("高级", "interview", NAMES[0])
    add("高级", "interview", NAMES[1])
    add("高级", "analyst", times=3)
    return counts


def verify(fixture):
    problems = list(fixture.errors)
    wanted = expected()
    for key in sorted(set(wanted) | set(fixture.seen), key=str):
        if wanted[key] != fixture.seen[key]:
            problems.append(f"{key}: {fixture.seen[key]} requests, not {wanted[key]}")
    for title in ("主线", "双平台"):
        if fixture.peak[title] < 2:
            problems.append(f"{title}: a round never had two requests in flight")
    # The switch happens after the failed round-1 attempts and covers everything later.
    models = [row[4] for row in fixture.log if row[0] == "双平台"]
    # actors, five answered decisions and four refused attempts
    if models != ["test"] * 10 + ["test2"] * (len(models) - 10):
        problems.append(f"model switch: {models}")
    return problems


class Model(BaseHTTPRequestHandler):
    def do_GET(self):
        self.reply(None)

    def do_POST(self):
        self.reply(json.loads(self.rfile.read(int(self.headers["Content-Length"]))))

    def reply(self, data):
        fixture = self.server.fixture
        status, body, delay, location = fixture.respond(
            self.path, self.headers.get("Authorization"), data
        )
        title = ""
        if data and len(data["messages"]) > 1:
            found = re.search(r'"议题":"([^"]*)"', data["messages"][1]["content"])
            title = found[1] if found else ""
        with fixture.lock:
            fixture.active[title] += 1
            fixture.peak[title] = max(fixture.peak[title], fixture.active[title])
        time.sleep(delay)
        with fixture.lock:
            fixture.active[title] -= 1
        content = json.dumps(body).encode()
        self.send_response(status)
        if location:
            self.send_header("Location", location)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(content)))
        self.end_headers()
        self.wfile.write(content)

    def log_message(self, *args):
        pass


class Server(ThreadingHTTPServer):
    def handle_error(self, request, client_address):
        # Refused certificates and killed clients are part of the test.
        if not isinstance(sys.exc_info()[1], OSError):
            super().handle_error(request, client_address)


def adb(*args, timeout=180):
    return subprocess.check_output(
        ["adb", *args], timeout=timeout, text=True
    ).strip()


def device_log():
    """Why a process died is only written here: the instrumentation just says that it did."""
    try:
        lines = adb("logcat", "-d", "-b", "main,system,crash", "-t", "4000").splitlines()
    except (subprocess.SubprocessError, OSError) as error:
        return [f"not available: {error}"]
    telling = re.compile(
        r"AndroidRuntime|DEBUG +:|libc +:|chromium|cr_|lowmemorykiller|ActivityManager|" + re.escape(PACKAGE)
    )
    return [line for line in lines if telling.search(line)][-120:]


class Bystander(RuntimeError):
    """Android ended the app because of another process, so the run says nothing about the app."""


def bystander(lines):
    """The provider whose process took the app along when it died, if that is how the app last ended.

    A WebView keeps the emoji font of Google Play services open, and Android ends every app that holds
    on to a provider when its process goes. Play services restarts while a fresh emulator settles in.
    """
    provider = ""
    for line in lines:
        if re.search(rf"(Start proc|Killing) \d+:{re.escape(PACKAGE)}/", line):
            found = re.search(r"depends on provider (\S+) in dying proc", line)
            provider = found[1] if found else ""
    return provider


def end_and_wait(fixture, port):
    """Ends the process under a running job, the way a system short of memory does. The job has to go on alone."""

    def until(what, condition, seconds):
        end = time.monotonic() + seconds
        while not condition():
            if time.monotonic() > end:
                raise RuntimeError(f"Waited in vain for {what}")
            time.sleep(0.5)

    def asked(step, name, turn, times):
        with fixture.lock:
            return fixture.seen["自动续跑", step, name, turn] >= times

    def rooted():
        # The device drops the connection while it switches, now and then before it has answered.
        try:
            if adb("shell", "id", "-u", timeout=20) == "0":
                return True
            adb("root", timeout=20)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            pass
        return False

    # Only root can start the service from outside, like the button in the notification does from within.
    until("root access", rooted, 60)
    adb("reverse", port, port)
    adb("shell", "am", "start-foreground-service", "-a", "resume", "-n", f"{PACKAGE}/.SimulationService")
    until("the second attempt", lambda: all(asked("both", n, 2, 2) for n in NAMES), 60)
    first = adb("shell", "pidof", PACKAGE)
    adb("shell", "kill", "-9", first)
    killed = time.monotonic()
    until("the job to go on", lambda: all(asked("both", n, 2, 3) for n in NAMES), 90)
    print(f"went on {time.monotonic() - killed:.1f} seconds after its process was ended", flush=True)
    assert adb("shell", "pidof", PACKAGE) != first
    until("the last section", lambda: asked("section", NAMES[2], 0, 1), 60)
    until("the service to stop", lambda: "SimulationService" not in adb(
        "shell", "dumpsys", "activity", "services", PACKAGE), 30)


def run_test(folder):
    key, cert = folder / "key", folder / "cert"
    subprocess.run(
        [
            "openssl",
            "req",
            "-x509",
            "-newkey",
            "rsa:2048",
            "-nodes",
            "-days",
            "1",
            "-subj",
            "/CN=box",
            "-keyout",
            key,
            "-out",
            cert,
        ],
        check=True,
        stderr=subprocess.PIPE,
    )
    # As openssl prints it for whoever wants to compare.
    fingerprint = subprocess.check_output(
        ["openssl", "x509", "-in", cert, "-noout", "-fingerprint", "-sha256"], text=True
    ).strip().partition("=")[2]
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(cert, key)
    with Server(("127.0.0.1", 0), Model) as server:
        # Handshakes belong to the request threads, so one failure does not stall the rest.
        server.socket = context.wrap_socket(
            server.socket, server_side=True, do_handshake_on_connect=False
        )
        server.fixture = fixture = Fixture()
        threading.Thread(target=server.serve_forever, daemon=True).start()
        port = f"tcp:{server.server_port}"
        adb("reverse", port, port)
        try:
            # Every phase is a new process: what survives has been saved on the device.
            for phase in ("main", "keep", "resume", "forgot", "leave", "revived"):
                if phase == "revived":
                    end_and_wait(fixture, port)
                adb("shell", "am", "force-stop", PACKAGE)
                result = adb(
                    "shell",
                    "am",
                    "instrument",
                    "-w",
                    "-e",
                    "phase",
                    phase,
                    "-e",
                    "key",
                    KEY,
                    "-e",
                    "port",
                    str(server.server_port),
                    "-e",
                    "diagnostics",
                    os.environ.get("GITHUB_ACTIONS", "false"),
                    "-e",
                    "fingerprint",
                    fingerprint,
                    f"{PACKAGE}.test/{PACKAGE}.PocketSmoke",
                    timeout=420,
                )
                print(phase, result, flush=True)
                if "Pocket smoke passed" not in result:
                    raise RuntimeError(f"Android regression checks failed in {phase}")
            problems = verify(fixture)
            if problems:
                raise RuntimeError("Unexpected requests:\n" + "\n".join(problems))
        except Exception:
            print("Latest requests (title, step, actor, round, model, status):")
            print(*fixture.log[-15:], sep="\n")
            print(*fixture.errors[:5], sep="\n")
            print("Device log:")
            lines = device_log()
            print(*lines, sep="\n", flush=True)
            if provider := bystander(lines):
                raise Bystander(f"Android ended the app together with {provider}") from None
            raise
        finally:
            server.shutdown()
            subprocess.run(["adb", "reverse", "--remove", port], timeout=20)


def self_test():
    """Recognition and answers, with requests shaped like Studio.request builds them."""
    sources = "".join(
        p.read_text(encoding="utf-8")
        for p in [
            *ROOT.glob("src/main/java/**/*.java"),
            *ROOT.glob("src/main/assets/*.js"),
        ]
    )
    for step, marker in {**STEPS, "probe": PROBE}.items():
        assert marker in sources, f"the app no longer says {marker!r} ({step})"

    fixture = Fixture()

    def ask(step, context=None, authorization="Bearer " + KEY, model="test", **extra):
        system = "用中文进行情景推演。任务" + STEPS[step]
        user = json.dumps(context, ensure_ascii=False, separators=(",", ":"))
        data = {
            "model": model,
            "max_tokens": LIMITS.get(step, 1024),
            "messages": [
                {"role": "system", "content": system},
                {"role": "user", "content": user},
            ],
        }
        status, body, _, location = fixture.respond(
            extra.get("path", "/v1/chat/completions"), authorization, data
        )
        return status, body["choices"][0]["message"]["content"] if status == 200 else ""

    status, reply = ask("actors", {"议题": "主线", "资料": QUOTE})
    assert status == 200 and len(json.loads(reply)["actors"]) == 5

    def decision(turn, name, memory, **more):
        return dict(
            议题="主线",
            轮次=turn,
            外部事件=[],
            公开记录=[],
            个人记忆=memory,
            我的关系=[],
            指定角色={"name": name, "goal": "保障通勤"},
            **more,
        )

    for attempt in range(1, 6):
        status, _ = ask("both", decision(1, "运营方", []))
        assert status == (503 if attempt <= 4 else 200), (attempt, status)
    status, reply = ask("both", decision(1, "乘客", []))
    assert status == 200 and json.loads(reply)["memory"] == "private0"

    forum = dict(decision(1, "乘客", []), 议题="双平台", 平台="论坛")
    assert ask("forum", forum)[0] == 200
    micro = dict(decision(1, "乘客", []), 议题="双平台", 平台="短动态")
    assert json.loads(ask("micro", micro)[1])["type"] == "post"
    assert ask("optimize", {"议题": "高级", "原问题": "为什么"})[1] == "可以举例说明吗"
    assert not fixture.errors, fixture.errors

    quick = [{"role": "system", "content": STEPS["quick"]}]
    for prompt, key in (
        ("根据资料提取 3–6 个角色。资料如下：\n社区", ("角色", 0)),
        ("第 2 轮。模拟所有角色", ("", 2)),
        ("生成总结报告", ("总结", 0)),
        ("根据资料提取 3–6 个角色。\n拒绝这份资料", ("拒绝", 0)),
        ("why?", ("追问", 0)),
    ):
        found = identify(quick + [{"role": "user", "content": prompt}])[0]
        assert found == ("quick", "quick", *key), (prompt, found)

    # Wrong key, key in the body, unknown step, broken expectation: all recorded.
    assert ask("actors", {"议题": "主线"}, authorization="Bearer x")[0] == 500
    assert ask("actors", {"议题": "主线", "资料": KEY})[0] == 500
    assert ask("actors", {"议题": "主线"}, path="/leak")[0] == 500
    data = {"model": "test", "messages": [{"role": "system", "content": "别的"}] * 2}
    assert fixture.respond("/v1/chat/completions", "Bearer " + KEY, data)[0] == 500
    assert ask("both", decision(1, "乘客", [{"轮次": 1, "备忘": "private0"}]))[0] == 500
    assert len(fixture.errors) == 5, fixture.errors
    assert verify(fixture), "an incomplete run must not pass"

    # Only a death that the system blames on somebody else's provider earns another try.
    font = "com.google.android.gms/.fonts.provider.FontsProvider"
    start = f"I ActivityManager: Start proc 7:{PACKAGE}/u0a1 for added application {PACKAGE}"
    along = (
        f"I ActivityManager: Killing 7:{PACKAGE}/u0a1 (adj 0): depends on provider {font}"
        " in dying proc com.google.android.gms.persistent (adj -10000)"
    )
    other = along.replace(PACKAGE, "com.example.other")
    crash = f"E AndroidRuntime: Process: {PACKAGE}, PID: 7"
    assert bystander([start, along, other]) == font
    assert not bystander([start, along, start, crash])
    assert not bystander([start, other, crash])
    print("self-test passed")


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        sys.exit(self_test())
    if adb("shell", "getprop", "ro.kernel.qemu") != "1":
        raise RuntimeError("Use a disposable Android emulator")
    for directory in ("debug", "androidTest/debug"):
        (apk,) = (Path("build/outputs/apk") / directory).glob("*.apk")
        print(adb("install", "-r", str(apk)))
    for left in (2, 1, 0):
        adb("shell", "pm", "clear", PACKAGE)
        # Otherwise the first run asks for notifications and the system dialog covers the app.
        if int(adb("shell", "getprop", "ro.build.version.sdk")) >= 33:
            adb("shell", "pm", "grant", PACKAGE, "android.permission.POST_NOTIFICATIONS")
        try:
            with tempfile.TemporaryDirectory() as tmp:
                run_test(Path(tmp))
            break
        except Bystander as error:
            if not left:
                raise
            print(f"{error}. Starting over.", flush=True)
