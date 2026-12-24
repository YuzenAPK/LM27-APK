#!/usr/bin/env python3
"""이번 배포에서 바뀐 것을 짧은 문구로 만든다 (디스코드 알림 · 릴리스 설명).
사용: changes.py <게임 폴더> <지난 게임 버전> <지난 게임 커밋> <지난 앱 커밋>   (비어 있어도 됨)
  게임: js/updates.js 업데이트 노트에서 지난 버전보다 새 항목. 버전이 그대로면 원본 커밋 제목(표준 입력, 한 줄에 하나)
  앱:   지난 앱 커밋 뒤로 android/ · app-src/ 를 바꾼 커밋의 '알림:' 줄. 없으면 커밋 제목"""
import re, subprocess, sys

def ver(v): return tuple(int(x) for x in re.findall(r'\d+', v)[:3])
def cut(s, n=90):
    s = re.sub(r'\s+', ' ', re.sub(r'[<>`*_|~]', '', s)).strip()
    return s if len(s) <= n else s[:n - 1].rstrip() + '…'
def few(items, n):
    out = ['- ' + cut(x) for x in items[:n]]
    return out + ([f'- 그 밖에 {len(items) - n}개'] if len(items) > n else [])

STR = r"'((?:[^'\\]|\\.)*)'"
def notes(src):
    """[(버전, 제목, [항목])]  최신이 먼저"""
    src = src[src.index('LIST:'):]
    marks = list(re.finditer(r"\bv:\s*'(\d+\.\d+\.\d+)'\s*,\s*date:", src))
    for i, m in enumerate(marks):
        b = src[m.start():marks[i + 1].start() if i + 1 < len(marks) else len(src)]
        t = re.search(r'\btitle:\s*' + STR, b)
        items = []
        for x in re.finditer(r'\bitems:\s*\[((?:\s*' + STR + r'\s*,?)*)\s*\]', b):
            items += [re.sub(r'\\(.)', r'\1', s) for s in re.findall(STR, x.group(1))]
        yield m.group(1), t.group(1) if t else '', items

def main(game, pver='', psha='', papp=''):
    out = []
    try: N = list(notes(open(game + '/js/updates.js', encoding='utf-8').read()))
    except (OSError, ValueError): N = []
    new = [n for n in N if ver(n[0]) > ver(pver)] if pver else N[:1]
    if new:
        its = [x for n in new for x in n[2]] or [n[1] for n in new]
        names = ' · '.join(f'{v} {cut(t, 40)}'.strip() for v, t, _ in new[:3])
        out += [f'게임 ({names})'] + few(its, 5)
    else:
        head = subprocess.run(['git', '-C', game, 'rev-parse', 'HEAD'], capture_output=True, text=True).stdout.strip()
        if psha and head and not head.startswith(psha):
            log = [l.strip() for l in sys.stdin.read().splitlines()] if not sys.stdin.isatty() else []
            log = [l for l in log if l and not l.startswith('Merge ')]
            out += ['게임 (버전 그대로, 세부 수정)'] + few(log[::-1], 5)
    if papp:
        r = subprocess.run(['git', 'log', '--format=%s%x1f%b%x1e', f'{papp}..HEAD', '--', 'android', 'app-src'], capture_output=True, text=True)
        app = []
        for c in filter(str.strip, r.stdout.split('\x1e')):
            s, _, b = c.strip().partition('\x1f')
            app += re.findall(r'^알림:\s*(.+)$', b, re.M) or [s]
        if app: out += ['앱'] + few(app, 4)
    print('\n'.join(out) if out else '바뀐 내용 없음 (다시 빌드)')
main(*sys.argv[1:5])
