"""Loopback-only deterministic origin for verify.ps1. No external HTTP requests."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import sys
import threading
import time

root = Path(sys.argv[1])
lock = threading.Lock()
retried = False


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        global retried
        mode = (root / 'mode.txt').read_text(encoding='utf-8').strip()
        status, body = 404, b''
        if mode == 'hold':
            (root / 'pending.txt').write_text('started')
            time.sleep(5)
        elif mode == 'retry':
            with lock:
                if retried:
                    status = 200
                    body = b'lua-5.9.9.tar.gz lua-5.10.1.tar.gz lua-5.11.0-rc1.tar.gz'
                else:
                    status, retried = 503, True
        elif mode == 'bad':
            status, body = 200, b'no version list'
        try:
            self.send_response(status)
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        except OSError:
            pass  # User cancelled or destroyed the Activity.


with ThreadingHTTPServer(('127.0.0.1', 0), Handler) as server:
    (root / 'port.txt').write_text(str(server.server_port))
    server.serve_forever()
