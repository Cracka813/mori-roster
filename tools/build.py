#!/usr/bin/env python3
"""Build the Mori Roster plugin jar (copy of mori-link's build_morilink.py, 2026-11-24) with the JDK's own javac + jar — no Gradle download needed.

It compiles against the exact Paper 26.3 server the plugin runs on: the server folder's versions/<mc>/paper-<mc>.jar
plus its libraries/ (Paper unpacks both on first start). Default server folder = the World Maker server on Cracka's PC (Mori layout); anyone else passes --server.

Usage:  py -3 tools\\build.py                         (from the repo folder)
        py -3 tools/build.py --server /opt/minecraft  (any Paper 26.x server folder that has been started once)
Output: build/MoriRoster-<version>.jar
"""
import argparse, glob, os, re, shutil, subprocess, sys, zipfile

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MOD = REPO
VERSION = open(os.path.join(MOD, 'VERSION')).read().strip()

def find_tool(name, java_home):
    exe = name + ('.exe' if os.name == 'nt' else '')
    for d in filter(None, [java_home and os.path.join(java_home, 'bin')] + os.environ.get('PATH', '').split(os.pathsep)):
        p = os.path.join(d, exe)
        if os.path.isfile(p): return p
    for root in (r'C:\Program Files\Eclipse Adoptium', r'C:\Program Files\Java', r'C:\Program Files\Microsoft'):
        for p in sorted(glob.glob(os.path.join(root, '*', 'bin', exe)), reverse=True): return p
    sys.exit(f'{name} not found — install a JDK 25 (winget install --id EclipseAdoptium.Temurin.25.JDK --exact)')

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--server', default=os.path.normpath(os.path.join(REPO, '..', '..', 'Minecraft', 'World Maker', 'server')))
    ap.add_argument('--java-home', default=os.environ.get('JAVA_HOME'))
    a = ap.parse_args()
    papers = glob.glob(os.path.join(a.server, 'versions', '*', 'paper-*.jar'))
    if not papers: sys.exit(f'no versions/*/paper-*.jar in {a.server} — start that Paper server once first')
    cp = papers + glob.glob(os.path.join(a.server, 'libraries', '**', '*.jar'), recursive=True)
    javac, jar = find_tool('javac', a.java_home), find_tool('jar', a.java_home)
    out = os.path.join(REPO, 'build'); cls = os.path.join(out, 'classes')
    shutil.rmtree(cls, ignore_errors=True); os.makedirs(cls)
    srcs = glob.glob(os.path.join(MOD, 'src', 'main', 'java', '**', '*.java'), recursive=True)
    argf = os.path.join(out, 'sources.txt'); open(argf, 'w').write('\n'.join(f'"{s}"'.replace('\\', '/') for s in srcs))
    print(f'compiling {len(srcs)} files against {os.path.basename(papers[0])} + {len(cp) - 1} libraries')
    r = subprocess.run([javac, '--release', '25', '-encoding', 'UTF-8', '-Xlint:all,-processing,-serial,-classfile,-path', '-cp', os.pathsep.join(cp), '-d', cls, '@' + argf])
    if r.returncode: sys.exit('compile failed')
    res = os.path.join(MOD, 'src', 'main', 'resources')
    for dp, _, fs in os.walk(res):
        for f in fs:
            src = os.path.join(dp, f); dst = os.path.join(cls, os.path.relpath(src, res)); os.makedirs(os.path.dirname(dst), exist_ok=True)
            if f == 'plugin.yml': open(dst, 'w', encoding='utf-8').write(open(src, encoding='utf-8').read().replace('${version}', VERSION))
            else: shutil.copy2(src, dst)
    for f in ('LICENSE', 'README.md'):
        if os.path.isfile(os.path.join(REPO, f)): shutil.copy2(os.path.join(REPO, f), os.path.join(cls, f))
    target = os.path.join(out, f'MoriRoster-{VERSION}.jar')
    if os.path.exists(target): os.remove(target)
    r = subprocess.run([jar, '--create', '--file', target, '-C', cls, '.'])
    if r.returncode: sys.exit('jar failed')
    with zipfile.ZipFile(target) as z: n = len(z.namelist())
    print(f'built {target} ({n} entries)')

if __name__ == '__main__':
    main()
