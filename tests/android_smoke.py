"""Exercise the debug app against an ephemeral HTTPS fixture on a disposable AVD."""

import base64
import json
import os
import ssl
import subprocess
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=180, text=True).strip()


def advanced_reply(index, context, names):
    relation = {"fromKind": "组织", "relation": "开通", "toKind": "交通"}
    if index == 51:
        return {
            "types": ["组织", "交通"],
            "edges": [relation],
            "aliases": [{"name": "夜间公交", "names": ["夜班车", "虚构别称"]}],
        }
    if index in (52, 53):
        assert len(context["资料"]) <= 4181
        if index == 52:
            return {"facts": []}
        quote = "社区开通夜间公交"
        assert quote in context["资料"]
        return {
            "facts": [
                dict(relation, **{"from": "社区", "to": "夜间公交", "quote": quote}),
                dict(
                    relation, **{"from": "社区", "to": "机场", "quote": "社区开通机场"}
                ),
            ]
        }
    if index == 54:
        return {
            "profiles": [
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
                for i, n in enumerate(names)
            ],
            "topics": ["交通"],
            "events": [{"round": 2, "text": "增加站点"}],
        }
    if 55 <= index <= 60:
        actor = (index - 55) % 2
        turn = (index - 55) // 2
        assert context["指定角色"]["name"] == names[actor]
        assert len(context["外部事件"]) == int(turn > 0)
        assert context["轮次"] == turn + 1
        assert context["模拟时间"] == f"第1天 {8 + turn * (3 if actor else 1):02d}:10"
        if actor:
            return {
                "forumType": "search" if turn == 1 else "post",
                "forum": "夜班车",
                "reply": 0,
                "memory": "仅论坛",
                "query": "社区",
            }
        return {"type": "post", "action": "夜间公交", "memory": "仅动态"}
    if index == 61:
        assert [x["编号"] for x in context["公开记录"]] == [1, 2, 4, 7, 8]
        return {"sections": [{"title": n, "query": n} for n in names]}
    if index == 62:
        return {"tool": "全景", "query": "夜班车"}
    if index == 63:
        assert any(
            x.get("to") == "夜间公交"
            for x in context["补查结果"][0]["results"][0]["匹配关系"]
        )
        return {"tool": "洞察", "query": "通勤", "queries": ["乘客", "居民"]}
    if index == 64:
        assert context["补查结果"][1]["count"] >= 2
        return {"tool": "原文", "query": "夜班车"}
    if index == 65:
        assert context["补查结果"][2]["count"] >= 1
        return {"tool": "采访", "actor": "居民", "query": "乘车经历？"}
    if index == 66:
        assert context["指定角色"]["name"] == "居民"
        return "受访者回答"
    if index == 67:
        assert context["补查结果"][3]["results"][0]["回答"] == "受访者回答"
    if index <= 69:
        return f"advanced-{index} #1"
    if index == 73:
        assert context["问题"] == "再查"
        assert "batch-71" not in str(context)
        return {"tool": "图谱", "query": "夜间公交"}
    if index == 74:
        assert context["补查结果"][0]["count"] > 0
        return {"tool": "记录", "query": "乘客"}
    if index == 75:
        assert len(context["补查结果"]) == 2
        return "查证完成"
    if index == 70:
        assert context["原问题"] == "为什么"
        return "可以举例说明吗"
    assert context["指定角色"]["name"] == names[index - 71]
    assert context["问题"] == "可以举例说明吗"
    return f"batch-{index}"


class Model(BaseHTTPRequestHandler):
    def do_POST(self):
        data = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        messages = data["messages"]
        self.server.calls.append(len(messages))
        if self.path != "/v1/chat/completions" or data["model"] != "test":
            return self.send_error(404)
        if self.headers.get("Authorization") != "Bearer temporary":
            return self.send_error(401)
        index = len(self.server.calls)
        if index in (8, 13):
            time.sleep(1.5)
        if index == 6:
            return self.send_error(429)
        if index == 7 and messages[-2]["content"] != "reply5":
            return self.send_error(400)
        reply = f"reply{index}"
        names = ["乘客", "居民", "运营方"]
        if index in (8, 26, 50):
            reply = json.dumps(
                {
                    "facts": [
                        {
                            "from": "社区",
                            "relation": "试行",
                            "to": "夜间公交",
                            "toKind": "交通",
                            "quote": "社区拟试行夜间公交",
                        },
                        {
                            "from": "社区",
                            "relation": "缺失",
                            "to": "河道",
                            "quote": "社区河道",
                        },
                    ],
                    "actors": [
                        {
                            "name": name,
                            "goal": "goal",
                            "target": names[(i + 1) % 3] if i else "",
                            "relation": "合作",
                        }
                        for i, name in enumerate([names[0], *names, "多余角色"])
                    ],
                }
            )
        elif index >= 51:
            value = advanced_reply(index, json.loads(messages[1]["content"]), names)
            reply = value if isinstance(value, str) else json.dumps(value)
        elif index == 28:
            assert json.loads(messages[1]["content"])["平台"] == "论坛"
            return self.send_error(429)
        elif index >= 27:
            context = json.loads(messages[1]["content"])
            if index >= 46:
                assert "secret-" not in messages[1]["content"]
                if index == 46:
                    assert len(context["公开记录"]) == 9
                    reply = json.dumps(
                        {"sections": [{"title": n, "query": n} for n in names]}
                    )
                else:
                    reply = f"split-{index}"
            else:
                step = index - 27 - int(index > 28)
                micro = step % 2 == 0
                channel = "短动态" if micro else "论坛"
                assert context["平台"] == channel
                assert len(context["公开记录"]) == step // 6 * 3
                for row in context["公开记录"]:
                    assert ("论坛" in row) != micro
                    assert ("动态" in row) == micro
                assert all(
                    e["备忘"] == "secret-" + channel for e in context["个人记忆"]
                )
                result = (
                    {"action": "micro-post", "type": "post", "ref": 0}
                    if micro
                    else {"forum": "forum-post", "reply": 0, "vote": 0}
                )
                reply = json.dumps(dict(result, memory="secret-" + channel))
        elif index == 12:
            return self.send_error(429)
        elif index > 8:
            context = json.loads(messages[1]["content"])
            if index == 19:
                assert len(context["公开记录"]) == 9
                assert "private" not in messages[1]["content"]
                reply = json.dumps(
                    {"sections": [{"title": name, "query": name} for name in names]}
                )
            elif 20 <= index <= 24:
                assert data["max_tokens"] == 512
                assert len(context["前文摘要"]) == max(0, index - 22)
                assert context["命中数量"] == 3
                assert any(e["origin"] == "模拟行动" for e in context["图谱证据"])
                assert len(context["全局统计"]) == 3
                assert "private" not in messages[1]["content"]
                assert context["相似记录"]
                assert context["相似记录"][0]["角色"] == context["当前章节"]["query"]
                if index == 20:
                    reply = json.dumps({"tool": "记录", "query": "居民"})
                elif index == 21:
                    assert context["补查结果"][0]["results"][0]["角色"] == "居民"
                    reply = json.dumps({"tool": "图谱", "query": "乘客"})
                else:
                    if index == 22:
                        assert context["补查结果"][1]["results"]
                    assert "如需补查" not in messages[0]["content"]
                    reply = "首轮记录 #1" if index < 24 else "native-report-24 #999"
            elif index == 25:
                assert context["指定角色"]["name"] == names[1]
                assert [e["编号"] for e in context["个人记忆"]] == [2, 5, 8]
                assert context["我的关系"] == []
                assert all(e["备忘"] == "private1" for e in context["个人记忆"])
                reply = "actor-answer"
            else:
                offset = index - 9 - int(index > 12)
                actor, turn = offset % 3, offset // 3
                assert context["指定角色"]["name"] == names[actor]
                assert [e["备忘"] for e in context["个人记忆"]] == [
                    f"private{actor}"
                ] * turn
                if actor == 0:
                    assert context["指定角色"]["goal"] == "保障通勤"
                if turn == 2 and actor < 2:
                    link = context["我的关系"][0]
                    assert link["状态"] == ["mute", "follow"][actor]
                    assert link["ref"] == actor + 2
                    assert link["起始轮次"] == 2
                if turn == 2 and actor == 0:
                    assert len(context["公开记录"]) == 4
                    assert all(row["角色"] != names[1] for row in context["公开记录"])
                else:
                    assert len(context["公开记录"]) == turn * 3
                if turn == 2 and actor == 1:
                    assert context["公开记录"][0]["角色"] == names[2]
                    target = next(
                        row for row in context["公开记录"] if row["编号"] == 1
                    )
                    assert target["论坛得票"] == 1 and target["传播分"] == 2
                if turn:
                    assert context["外部事件"][0]["text"] == "增加班次"
                decision = [
                    ["post"] * 3,
                    ["mute", "follow", "repost"],
                    ["unmute", "unfollow", "post"],
                ]
                reply = json.dumps(
                    {
                        "action": "action",
                        "forum": "post",
                        "reply": int(turn > 0),
                        "type": decision[turn][actor],
                        "ref": [2, 3, 1][actor] if turn else 0,
                        "vote": int(turn == 1 and actor == 2),
                        "memory": f"private{actor}",
                    }
                )
        answer = {"message": {"content": reply}}
        body = json.dumps({"choices": [answer]}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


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
            "/CN=127.0.0.1",
            "-addext",
            "subjectAltName=IP:127.0.0.1",
            "-keyout",
            key,
            "-out",
            cert,
        ],
        check=True,
        stderr=subprocess.PIPE,
    )
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(cert, key)
    with ThreadingHTTPServer(("127.0.0.1", 0), Model) as server:
        server.socket = context.wrap_socket(server.socket, server_side=True)
        server.calls = []
        threading.Thread(target=server.serve_forever, daemon=True).start()
        port = f"tcp:{server.server_port}"
        adb("reverse", port, port)
        try:
            result = adb(
                "shell",
                "am",
                "instrument",
                "-w",
                "-e",
                "port",
                str(server.server_port),
                "-e",
                "diagnostics",
                os.environ.get("GITHUB_ACTIONS", "false"),
                "-e",
                "cert",
                base64.b64encode(cert.read_bytes()).decode(),
                "io.mirofish.pocket.test/io.mirofish.pocket.PocketSmoke",
            )
            print(result, server.calls)
            if (
                "Pocket smoke passed" not in result
                or server.calls != [2, 4, 6, 8, 10, 2, 12] + [2] * 68
            ):
                raise RuntimeError("Android regression checks failed")
        finally:
            server.shutdown()
            adb("reverse", "--remove", port)


if __name__ == "__main__":
    if adb("shell", "getprop", "ro.kernel.qemu") != "1":
        raise RuntimeError("Use a disposable Android emulator")
    for directory in ("debug", "androidTest/debug"):
        (apk,) = (Path("build/outputs/apk") / directory).glob("*.apk")
        print(adb("install", "-r", str(apk)))
    with tempfile.TemporaryDirectory() as tmp:
        run_test(Path(tmp))
