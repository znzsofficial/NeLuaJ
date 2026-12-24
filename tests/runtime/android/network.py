"""Serve only the fixed HTTP scenarios while verify.ps1 drives a disposable AVD."""
import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import subprocess
import threading
import time
from urllib.parse import urlsplit, parse_qs


class Fixture(BaseHTTPRequestHandler):
    lock = threading.Lock()
    holds = {}
    retries = set()

    def do_GET(self):
        url = urlsplit(self.path)
        key = parse_qs(url.query).get("id", [""])[0]
        if url.path == "/ok":
            return self.reply(200, "ok")
        if url.path == "/miss":
            return self.reply(404)
        if url.path == "/drop":
            self.log_message("closing without headers")
            self.close_connection = True
            return
        if url.path == "/slow":
            time.sleep(3.5)  # longer than the client's 2.5 s socket timeout
            return self.reply(200)
        if not key.isdigit() or len(key) > 20:
            return self.reply(400)
        with self.lock:
            if len(self.holds) >= 32 and key not in self.holds:
                return self.reply(429)
            hold = self.holds.setdefault(key, threading.Event())
            if url.path == "/retry":
                first = key not in self.retries
                self.retries.add(key)
        if url.path == "/retry":
            return self.reply(503 if first else 200, "恢复")
        if url.path == "/hold":
            hold.set()
            time.sleep(2.5)
            return self.reply(200)
        if url.path == "/ready":
            return self.reply(200 if hold.wait(1.5) else 404, "ready")
        return self.reply(404)

    def reply(self, status, body=""):
        data = body.encode("utf-8")
        try:
            self.send_response(status)
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
        except ConnectionError:  # expected after cancellation and read timeout
            pass


def main():
    args = argparse.ArgumentParser()
    args.add_argument("--serial", required=True)
    args.add_argument("--sdk", required=True)
    args.add_argument("--evidence", required=True)
    args.add_argument("--phone", action="store_true")
    opts = args.parse_args()
    with ThreadingHTTPServer(("127.0.0.1", 0), Fixture) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cmd = ["pwsh", "-NoProfile", "-File", str(Path(__file__).with_name("verify.ps1")),
               "-Serial", opts.serial, "-Sdk", opts.sdk, "-Evidence", opts.evidence,
               "-FixturePort", str(server.server_port)]
        if opts.phone:
            cmd.append("-PhoneD8")
        try:
            return subprocess.call(cmd)
        finally:
            server.shutdown()


if __name__ == "__main__":
    raise SystemExit(main())
