"""The media over a line whose speed changes: /line?0=8000,45=700 (kbit/s from that second on, shared by every connection; begins now). /where: the boxes of a file."""
import http.server, json, os, re, struct, sys, threading, time
D = sys.argv[1]; plan = [(0, 20000)]; t0 = time.monotonic(); lock = threading.Lock(); free = 0.0
def speed(): 
    s = time.monotonic() - t0; return [k for at, k in plan if at <= s][-1] * 125.0
def take(n):
    global free
    with lock:
        now = time.monotonic(); free = max(free, now) + n / speed(); w = free - now
    if w > 0: time.sleep(w)
def boxes(f):
    b = open(f, 'rb').read(200000); i = 0; r = {}
    while i + 8 <= len(b):
        n, k = struct.unpack('>I4s', b[i:i+8]); k = k.decode('latin1')
        if k == 'moof': break
        r.setdefault(k, [i, i + n - 1]); i += n
    return dict(init=[0, r['moov'][1]], index=r['sidx'], size=os.path.getsize(f))
class H(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    def log_message(self, *a): pass
    def text(self, s):
        self.send_response(200); self.send_header('Content-Length', str(len(s))); self.end_headers(); self.wfile.write(s.encode())
    def do_GET(self):
        global plan, t0, free
        p, _, q = self.path.partition('?')
        if p == '/line':
            plan = sorted((int(a), int(b)) for a, b in re.findall(r'(\d+)=(\d+)', q)); t0 = time.monotonic(); free = 0.0; return self.text('ok')
        if p == '/where': return self.text(json.dumps({x[:-4]: boxes(f'{D}/{x}') for x in os.listdir(D) if x.endswith('.mp4')}))
        f = D + p; n = os.path.getsize(f); m = re.match(r'bytes=(\d+)-(\d*)', self.headers.get('Range') or ''); a = int(m[1]) if m else 0; b = min(int(m[2]) if m and m[2] else n - 1, n - 1)
        time.sleep(0.08)                                          # the way there and back
        self.send_response(206 if m else 200); self.send_header('Content-Type', 'video/mp4'); self.send_header('Content-Length', str(b - a + 1))
        if m: self.send_header('Content-Range', f'bytes {a}-{b}/{n}')
        self.end_headers()
        with open(f, 'rb') as o:
            o.seek(a); left = b - a + 1
            try:
                while left > 0:
                    c = o.read(min(8192, left)); take(len(c)); self.wfile.write(c); left -= len(c)
            except OSError: self.close_connection = True
class S(http.server.ThreadingHTTPServer):
    daemon_threads = True
if __name__ == '__main__': S(('127.0.0.1', 8099), H).serve_forever()
