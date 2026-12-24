#!/usr/bin/env python3
"""바뀐 파일만 받는 업데이트용 파일 목록 · 사이트 만들기 (워크플로가 부른다)

  list <www>                          www/lm27-files.json 을 만든다 (APK 안에 들어감: 앱이 자기 파일의 해시를 안다)
  site <www> <out> <code> <name> <native>
                                      GitHub Pages에 올릴 폴더: f/<sha256> 파일들 + manifest.json (+ robots.txt · .nojekyll)
                                      첫 화면(index.html)은 두지 않는다. 파일 이름이 해시라 주소만으로는 무슨 파일인지 알 수 없다

경로 키는 앱이 받는 요청 경로와 같게 "/js/x.js" 꼴 (www 기준, 앞에 /).
"""
import hashlib, json, os, shutil, sys

SKIP = {'lm27-files.json'}


def files(www):
    out = {}
    for d, _, fs in os.walk(www):
        for f in fs:
            p = os.path.join(d, f)
            rel = '/' + os.path.relpath(p, www).replace(os.sep, '/')
            if rel.lstrip('/') in SKIP:
                continue
            h = hashlib.sha256()
            with open(p, 'rb') as fh:
                for b in iter(lambda: fh.read(1 << 20), b''):
                    h.update(b)
            out[rel] = [h.hexdigest(), os.path.getsize(p)]
    return dict(sorted(out.items()))


def main():
    mode = sys.argv[1]
    www = sys.argv[2]
    fs = files(www)
    if mode == 'list':
        with open(os.path.join(www, 'lm27-files.json'), 'w') as fh:
            json.dump({'files': fs}, fh, separators=(',', ':'))
        print(f'파일 목록: {len(fs)}개 · {sum(v[1] for v in fs.values()) / 1048576:.1f}MB')
    elif mode == 'site':
        out, code, name, native = sys.argv[3], int(sys.argv[4]), sys.argv[5], sys.argv[6]
        os.makedirs(os.path.join(out, 'f'), exist_ok=True)
        for rel, (sha, _) in fs.items():
            dst = os.path.join(out, 'f', sha)
            if not os.path.exists(dst):
                shutil.copyfile(os.path.join(www, rel.lstrip('/')), dst)
        with open(os.path.join(out, 'manifest.json'), 'w') as fh:
            json.dump({'code': code, 'name': name, 'native': native, 'files': fs}, fh, separators=(',', ':'), ensure_ascii=False)
        with open(os.path.join(out, 'robots.txt'), 'w') as fh:
            fh.write('User-agent: *\nDisallow: /\n')
        open(os.path.join(out, '.nojekyll'), 'w').close()
        print(f'사이트: 파일 {len(fs)}개 (내용 {len(os.listdir(os.path.join(out, "f")))}개) · 버전 코드 {code} · native {native}')
    else:
        sys.exit('알 수 없는 모드: ' + mode)


if __name__ == '__main__':
    main()
