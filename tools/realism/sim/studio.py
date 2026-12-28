"""Local, single-job UI for generating fresh TD seeds. Run with Python, no game server needed."""
from __future__ import annotations

import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import secrets
import sys
import threading
import time
import traceback

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT))

from tools.realism.sim.fresh import Request, generate, parse_seed, same_window
from tools.realism.sim.viewer import page

IDLE_SECONDS = 180


def parse_request(body):
    keys = {'seed', 'x', 'z', 'size', 'density', 'rivers'}
    if not isinstance(body, dict) or set(body) != keys:
        raise ValueError('시드, 좌표, 크기, 나무 밀도, 강과 호수 설정을 모두 확인하세요.')
    return Request(**{**body, 'seed': parse_seed(body['seed'])})


class Studio:
    """Run only one calculation. A failed attempt leaves the last usable scene untouched."""

    def __init__(self, initial=None, models=None):
        if initial is not None and (initial.get('mode') != 'seed' or initial.get('schema') != 1):
            raise ValueError('새 시드로 만든 result.json을 지정하세요.')
        self.current = initial
        self.models = models
        self.lock = threading.Lock()
        self.changed = threading.Condition(self.lock)
        self.job = None
        self.info = dict(busy=False, generation=0, message='', error='')
        self.started = 0.
        self.session = None
        self.expires = 0.

    def status(self, *, wait=False):
        with self.changed:
            if wait and self.info['busy']:
                self.changed.wait(timeout=1.)
            now = time.monotonic()
            return dict(self.info, watch=True, elapsed=int(now-self.started) if self.info['busy'] else 0,
                        warm=not self.info['busy'] and self.session is not None and now < self.expires)

    def release(self, *, idle=False):
        with self.lock:
            if self.info['busy'] or (idle and time.monotonic() < self.expires):
                return False
            if self.session is not None:
                session, self.session = self.session, None
                try:
                    session.close()
                except (RuntimeError, OSError):
                    traceback.print_exc()
                    self.info['error'] = '모델을 닫는 중 오류가 발생했습니다. 실행 기록을 확인하세요.'
                    return False
            return True

    def progress(self, message):
        with self.changed:
            self.info['message'] = message
            self.changed.notify_all()

    def start(self, request):
        with self.lock:
            if self.info['busy']:
                return False
            self.info.update(busy=True, message='새 시드 계산을 준비하고 있습니다.', error='', seed=str(request.seed))
            self.started = time.monotonic()
            self.job = threading.Thread(target=self.compute, args=(request,), name='seed-generation')
            self.job.start()
            return True

    def compute(self, request):
        try:
            if self.session is None:
                from tools.realism.sim.native.run import WarmSession
                self.session = WarmSession(models=self.models)
            prev = self.current if self.current and same_window(self.current, request) else None
            result = generate(request, previous=prev, models=self.models, progress=self.progress,
                              session=self.session)
            # An invalid export must not replace the last scene, even on serialization errors.
            page(result)
        except Exception as exc:
            traceback.print_exc()
            reason = str(exc).splitlines()[0][:220] if str(exc) else type(exc).__name__
            if 'another probe suite holds' in reason:
                reason = '다른 지형 실험이 실행 중입니다. 완료 후 다시 시도하세요.'
            with self.changed:
                self.expires = 0.
                self.info.update(busy=False, message='', error='생성하지 못했습니다. ' + reason)
                self.changed.notify_all()
            self.release(idle=True)
        else:
            with self.changed:
                self.current = result
                self.expires = time.monotonic() + IDLE_SECONDS
                self.info.update(busy=False, message='', generation=self.info['generation']+1)
                self.changed.notify_all()


class LocalServer(ThreadingHTTPServer):
    def __init__(self, studio):
        super().__init__(('127.0.0.1', 0), Handler)
        self.studio = studio
        self.host = f'127.0.0.1:{self.server_port}'
        self.prefix = '/' + secrets.token_urlsafe(24) + '/'
        self.url = f'http://{self.host}{self.prefix}'
        self.timeout = 2


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass  # No request paths or session tokens in access logs.

    def setup(self):
        super().setup()
        self.connection.settimeout(10)

    def send(self, status, body, mime='application/json', download=False):
        raw = (json.dumps(body, ensure_ascii=False) if mime == 'application/json' else body).encode('utf-8')
        self.send_response(status)
        self.send_header('Content-Type', mime + '; charset=utf-8')
        self.send_header('Content-Length', str(len(raw)))
        self.send_header('Cache-Control', 'no-store')
        self.send_header('Referrer-Policy', 'no-referrer')
        self.send_header('X-Content-Type-Options', 'nosniff')
        self.send_header('Content-Security-Policy', "default-src 'none'; script-src 'unsafe-inline'; "
                         "style-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; "
                         "base-uri 'none'; form-action 'none'")
        if download:
            self.send_header('Content-Disposition', 'attachment; filename="terrain.html"')
        self.end_headers()
        self.wfile.write(raw)

    def allowed(self, suffix):
        return self.headers.get('Host') == self.server.host and self.path == self.server.prefix + suffix

    def do_GET(self):
        studio = self.server.studio
        if self.allowed('status'):
            return self.send(200, studio.status(wait=self.headers.get('Prefer') == 'wait=1'))
        with studio.lock:
            current = studio.current
            version = studio.info['generation']
        if self.allowed(''):
            html = page(current, live=True, generation=version)
            return self.send(200, html, 'text/html')
        if current and self.allowed('snapshot'):
            return self.send(200, page(current), 'text/html', download=True)
        self.send(404, {})

    def do_POST(self):
        if (not (self.allowed('generate') or self.allowed('release'))
                or self.headers.get('Origin') != 'http://' + self.server.host
                or self.headers.get_content_type() != 'application/json' or 'Transfer-Encoding' in self.headers):
            return self.send(403, {})
        try:
            count = int(self.headers.get('Content-Length', 0))
            if not 0 < count <= 1024:
                return self.send(413, {})
            data = self.rfile.read(count)
            if len(data) != count:
                return self.send(400, {})
            body = json.loads(data)
            if self.allowed('release') and body == {}:
                return self.send(200 if self.server.studio.release() else 409, {})
            if not self.allowed('generate'):
                return self.send(400, {})
            request = parse_request(body)
        except (ValueError, RecursionError) as exc:
            return self.send(400, dict(error=str(exc)))
        if not self.server.studio.start(request):
            return self.send(409, dict(error='계산 중입니다. 완료 후 다시 시도하세요.'))
        self.send(202, dict(seed=str(request.seed)))


def main(argv=None):
    parser = argparse.ArgumentParser(description='이 PC에서만 열리는 새 시드 실험실을 시작합니다.')
    parser.add_argument('--initial', type=Path, help='처음에 표시할 새 시드 결과 폴더 또는 result.json')
    parser.add_argument('--models', type=Path, help='설치 모델 폴더')
    args = parser.parse_args(argv)
    initial = args.initial
    if initial and initial.is_dir():
        initial = initial / 'result.json'
    studio = Studio(json.loads(initial.read_bytes()) if initial else None, args.models)
    with LocalServer(studio) as server:
        print(server.url, flush=True)
        end = time.monotonic() + 24 * 3600
        try:
            while time.monotonic() < end or studio.status()['busy']:
                server.handle_request()
                studio.release(idle=True)
        except KeyboardInterrupt:
            pass
    if studio.job:
        studio.job.join()
    studio.release()


if __name__ == '__main__':
    main()
