#!/usr/bin/env python3
"""Exercise the Android client with disposable, loopback-only sing-box servers."""
import argparse
import base64
import http.server
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import tempfile
import threading
import time
import uuid

LOOP = "127.0.0.1"
TARGET = "198.51.100.44"
PORTS = range(23941, 23946)


def b64(data):
    if isinstance(data, str):
        data = data.encode()
    return base64.urlsafe_b64encode(data).decode().rstrip("=")


class Echo(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path != "/ok":
            return self.send_error(404)
        self.send_response(200)
        self.end_headers()
        self.wfile.write(b"TunneLight-local-check\n")


def fixtures(folder, box, format_name="base64"):
    def output(*args, data=None):
        return subprocess.check_output(args, cwd=folder, input=data)

    output("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
           "-subj", "/CN=test.example", "-keyout", "test.key", "-out", "test.crt")
    pem = output("openssl", "x509", "-in", "test.crt", "-pubkey", "-noout")
    der = output("openssl", "pkey", "-pubin", "-outform", "DER", data=pem)
    pin_digest = hashlib.sha256(der).digest()
    private, public = [line.split()[-1] for line in
                       output(box, "generate", "reality-keypair").decode().splitlines() if line.strip()]
    uid, password = str(uuid.uuid4()), secrets.token_hex(12)
    flow, cipher = "xtls-rprx-vision", "aes-128-gcm"
    tls = dict(enabled=True, server_name="test.example")
    entries = [
        dict(type="shadowsocks", method=cipher, password=password),
        dict(type="vless", users=[dict(uuid=uid)]),
        dict(type="vmess", users=[dict(uuid=uid)]),
        dict(type="trojan", users=[dict(password=password)],
             tls=dict(tls, certificate_path="test.crt", key_path="test.key")),
        dict(type="vless", users=[dict(uuid=uid, flow=flow)], tls=dict(tls, reality=dict(
            enabled=True, handshake=dict(server=LOOP, server_port=23944),
            private_key=private, short_id=["aabbccdd"]))),
    ]
    for entry, port in zip(entries, PORTS):
        entry.update(listen=LOOP, listen_port=port, tag=f"test-{port}")
    config = dict(log=dict(level="info"), inbounds=entries,
                  outbounds=[dict(type="direct", tag="fixture")],
                  route=dict(rules=[
                      dict(ip_cidr=TARGET+"/32", action="route", outbound="fixture",
                           override_address=LOOP, override_port=23949),
                      dict(action="reject")]))
    (folder / "test.json").write_text(json.dumps(config))
    output(box, "check", "-c", "test.json")
    if format_name == "sing-box":
        outbounds = [
            dict(tag="Shadowsocks", method=cipher, password=password),
            dict(tag="VLESS", uuid=uid),
            dict(tag="VMess", uuid=uid, security="auto", alter_id=0),
            dict(tag="Trojan", password=password, tls=dict(
                tls, certificate_public_key_sha256=base64.b64encode(pin_digest).decode())),
            dict(tag="Reality", uuid=uid, flow=flow, tls=dict(
                tls, utls=dict(enabled=True, fingerprint="chrome"),
                reality=dict(enabled=True, public_key=public, short_id="aabbccdd"))),
        ]
        for outbound, inbound in zip(outbounds, entries):
            outbound.update(type=inbound["type"], server=LOOP, server_port=inbound["listen_port"])
        subscription = json.dumps(dict(outbounds=outbounds), separators=(",", ":"))
        (folder / "client.json").write_text(subscription)
        output(box, "check", "-c", "client.json")
        return subscription
    pin = b64(pin_digest)
    vm = dict(ps="VMess", add=LOOP, port=23943, id=uid, net="tcp")
    return b64("\n".join([
        f"ss://{b64(cipher+':'+password)}@{LOOP}:23941#Shadowsocks",
        f"vless://{uid}@{LOOP}:23942#VLESS",
        "vmess://"+b64(json.dumps(vm)),
        f"trojan://{password}@{LOOP}:23944?sni=test.example&pinSHA256={pin}#Trojan",
        f"vless://{uid}@{LOOP}:23945?flow={flow}&security=reality&sni=test.example&pbk={public}&sid=aabbccdd#Reality",
    ]))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["check", "serve", "probe"])
    parser.add_argument("--box", default="sing-box")
    parser.add_argument("--serial", default=os.getenv("ANDROID_SERIAL", ""))
    parser.add_argument("--format", choices=["base64", "sing-box"], default="base64")
    parser.add_argument("--output", type=Path,
                        help="Write the disposable subscription to a new private file")
    args = parser.parse_args()
    if args.mode == "probe" and args.output:
        parser.error("Only check and serve can generate a subscription")
    if args.mode != "check" and not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Specify an isolated test emulator using --serial emulator-NNNN")

    def adb(*cmd):
        return subprocess.check_output(["adb", "-s", args.serial, *cmd], text=True)

    if args.mode == "probe":
        if " dev tun" not in adb("shell", "ip", "route", "get", TARGET):
            raise SystemExit("No TUN route on the emulator")
        response = adb("shell", f"(printf 'GET /ok HTTP/1.0\\r\\nHost: {TARGET}\\r\\n\\r\\n'; sleep 1) "
                                f"| nc -n -w 6 -W 6 {TARGET} 8080")
        if "TunneLight-local-check" not in response:
            raise SystemExit("No local echo")
        print(response.strip())
        return

    box = shutil.which(args.box)
    if not box:
        parser.error("Specify a sing-box executable using --box")
    box = str(Path(box).resolve())
    with tempfile.TemporaryDirectory(prefix="tunnelight-") as tmp:
        subscription = fixtures(Path(tmp), box, args.format)
        if args.output:
            # Never overwrite an existing path or expose credentials in captured logs.
            with os.fdopen(os.open(args.output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600),
                           "w") as stream:
                stream.write(subscription + "\n")
        if args.mode == "check":
            print("Local fixture configuration OK")
            return
        forwards = []
        with http.server.ThreadingHTTPServer((LOOP, 23949), Echo) as httpd:
            threading.Thread(target=httpd.serve_forever, daemon=True).start()
            core = subprocess.Popen([box, "run", "-c", "test.json"], cwd=tmp)
            try:
                time.sleep(0.6)
                if core.poll() is not None:
                    raise SystemExit("Could not start sing-box")
                for port in PORTS:
                    spec = f"tcp:{port}"
                    adb("reverse", "--no-rebind", spec, spec)
                    forwards.append(spec)
                if args.output:
                    print(f"测试订阅已写入 {args.output}。按 Ctrl+C 结束。", flush=True)
                else:
                    print("一次性测试订阅，粘贴到模拟器的导入框。按 Ctrl+C 结束。", flush=True)
                    print(subscription, flush=True)
                core.wait()
            except KeyboardInterrupt:
                pass
            finally:
                core.terminate()
                core.wait(timeout=5)
                for spec in forwards:
                    subprocess.run(["adb", "-s", args.serial, "reverse", "--remove", spec], check=False)
                httpd.shutdown()


if __name__ == "__main__":
    main()
