"""ops/datadog의 알림·대시보드 JSON을 Datadog에 반영한다.

알림은 이름, 대시보드는 제목으로 찾아 있으면 고치고 없으면 만든다. 알림은 먼저 Datadog 검사(validate)를 거친다.
저장소에 없는 `managed-by:ops-datadog` 알림은 목록만 보여 주고, `--prune`을 줄 때만 지운다.

    DATADOG_API_KEY=... DATADOG_APP_KEY=... python ops/datadog/apply.py [--dry-run] [--prune]

DATADOG_SITE가 없으면 us5.datadoghq.com을 쓴다. 키 값은 출력하지 않는다.
"""
import glob
import json
import os
import sys
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
SITE = os.environ.get('DATADOG_SITE', 'us5.datadoghq.com')
HEADERS = {
    'DD-API-KEY': os.environ['DATADOG_API_KEY'],
    'DD-APPLICATION-KEY': os.environ['DATADOG_APP_KEY'],
    'Content-Type': 'application/json',
}
sys.stdout.reconfigure(encoding='utf-8')
DRY = '--dry-run' in sys.argv
PRUNE = '--prune' in sys.argv


def call(method, path, body=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(f'https://api.{SITE}{path}', data=data, method=method, headers=HEADERS)
    for attempt in range(3):
        try:
            with urllib.request.urlopen(req, timeout=30) as res:
                text = res.read().decode()
                return json.loads(text) if text else None
        except urllib.error.HTTPError as e:
            sys.exit(f'{method} {path} -> {e.code} {e.read().decode()[:500]}')
        except (urllib.error.URLError, TimeoutError) as e:
            if attempt == 2:
                sys.exit(f'{method} {path} -> {e}')


def files(folder):
    for path in sorted(glob.glob(os.path.join(HERE, folder, '*.json'))):
        with open(path, encoding='utf-8') as f:
            yield os.path.basename(path), json.load(f)


def monitors():
    live = {m['name']: m for m in call('GET', '/api/v1/monitor?monitor_tags=managed-by:ops-datadog')}
    seen = set()
    for fname, body in files('monitors'):
        seen.add(body['name'])
        call('POST', '/api/v1/monitor/validate', body)
        old = live.get(body['name'])
        print(f"monitor {'update' if old else 'create'}: {fname} ({old['id'] if old else 'new'})")
        if not DRY:
            if old:
                call('PUT', f"/api/v1/monitor/{old['id']}", body)
            else:
                call('POST', '/api/v1/monitor', body)
    for name, m in live.items():
        if name not in seen:
            print(f"monitor {'delete' if PRUNE else 'not in repo'}: {m['id']} {name}")
            if PRUNE and not DRY:
                call('DELETE', f"/api/v1/monitor/{m['id']}")


def dashboards():
    # 목록은 한 번에 최대 100개라 끝까지 넘겨 받는다.
    found, start = [], 0
    while True:
        page = call('GET', f'/api/v1/dashboard?count=100&start={start}')['dashboards']
        found += page
        if len(page) < 100:
            break
        start += 100
    live = {d['title']: d for d in found}
    for fname, body in files('dashboards'):
        old = live.get(body['title'])
        print(f"dashboard {'update' if old else 'create'}: {fname} ({old['id'] if old else 'new'})")
        if not DRY:
            if old:
                call('PUT', f"/api/v1/dashboard/{old['id']}", body)
            else:
                call('POST', '/api/v1/dashboard', body)


monitors()
dashboards()
