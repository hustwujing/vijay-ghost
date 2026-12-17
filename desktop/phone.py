"""One-shot signaling page. Executed via SSH inside the phone's Python runtime."""
import http.server
import json
import select
import secrets
import subprocess
import sys
import time

page = json.loads(input())
path = "/" + secrets.token_urlsafe(18)
answered = False
done = False


class Page(http.server.BaseHTTPRequestHandler):
    def setup(self):
        super().setup()
        self.connection.settimeout(4)

    def log_message(self, *args):
        pass

    def reply(self, body):
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("X-Frame-Options", "DENY")
        self.end_headers()
        self.wfile.write(body)

    def valid(self):
        return self.path == path and self.headers.get("Host") == host

    def do_GET(self):
        if not self.valid() or answered:
            return self.send_error(404)
        self.reply(page.encode())

    def do_POST(self):
        global answered, done
        if not self.valid() or self.headers.get("Origin") != "http://" + host:
            return self.send_error(403)
        size = int(self.headers.get("Content-Length", 0))
        if not 0 < size <= 65536:
            return self.send_error(400)
        data = json.loads(self.rfile.read(size))
        if data.get("type") == "answer" and not answered:
            answered = True
        elif data.get("type") == "stop":
            done = True
        else:
            return self.send_error(409)
        print(json.dumps(data), flush=True)
        self.reply(b"OK")


with http.server.HTTPServer(("127.0.0.1", 0), Page) as server:
    host = "127.0.0.1:%d" % server.server_port
    url = "http://" + host + path
    print(url, flush=True)
    if sys.argv[1:] != ["--local"]:
        subprocess.Popen(["termux-open-url", url], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    server.timeout = 1
    deadline = time.monotonic() + 1200
    while not done and time.monotonic() < deadline:
        if select.select([sys.stdin], [], [], 0)[0]:
            break
        server.handle_request()
