"""Build the real SpotiFLAC engine. Does not enable providers or alter app data.

Run --check to verify prerequisites without downloading or compiling anything.
The regular build resolves the exact Go modules recorded by upstream go.sum.
All Go caches and installed build tools stay under this repository's work/.
"""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'third_party' / 'spotiflac-mobile' / 'go_backend'
NDK_VERSION = '29.0.14206865'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check', action='store_true')
    parser.add_argument('--go', default=shutil.which('go'))
    parser.add_argument('--sdk', default=os.environ.get('ANDROID_HOME') or
                        str(Path(os.environ.get('LOCALAPPDATA', '')) / 'Android' / 'Sdk'))
    options = parser.parse_args()
    if options.go:
        options.go = str(Path(options.go).resolve())
    required = re.search(r'^go (\S+)', (SOURCE / 'go.mod').read_text(), re.M).group(1)
    sdk = Path(options.sdk).resolve()
    ndk = sdk / 'ndk' / NDK_VERSION
    missing = []
    if not options.go or not Path(options.go).is_file():
        missing.append(f'Go {required} or newer (--go PATH)')
    else:
        version = subprocess.check_output([options.go, 'version'], text=True)
        actual = re.search(r'go(\d+)\.(\d+)(?:\.(\d+))?', version)
        if not actual or tuple(int(x or 0) for x in actual.groups()) < tuple(map(int, required.split('.'))):
            missing.append(f'Go {required} or newer; found {version.strip()}')
    if not (ndk / 'source.properties').is_file():
        missing.append(f'Android NDK {NDK_VERSION}: {ndk}')
    if not os.environ.get('JAVA_HOME') or not (Path(os.environ['JAVA_HOME']) / 'bin').is_dir():
        missing.append('JAVA_HOME pointing to a JDK')
    if missing:
        print('Native build prerequisites missing:\n- ' + '\n- '.join(missing))
        return 2
    print('Native build prerequisites OK')
    if options.check:
        return 0
    work = ROOT / 'work' / 'native-backend'
    tools = work / 'bin'
    tools.mkdir(parents=True, exist_ok=True)
    output = ROOT / 'app' / 'libs' / 'gobackend.aar'
    output.parent.mkdir(parents=True, exist_ok=True)
    staging = work / 'gobackend.aar'
    env = os.environ.copy()
    if os.name == 'nt':
        # cgo parses CC as words; gomobile's NDK compiler path must have no spaces.
        import ctypes
        buffer = ctypes.create_unicode_buffer(32768)
        if ctypes.windll.kernel32.GetShortPathNameW(str(ndk), buffer, len(buffer)):
            ndk = Path(buffer.value)
    env.update(ANDROID_HOME=str(sdk), ANDROID_NDK_HOME=str(ndk),
               GOPATH=str(work / 'go'), GOMODCACHE=str(work / 'modules'),
               GOCACHE=str(work / 'cache'), GOBIN=str(tools), GOTOOLCHAIN='local')
    env['PATH'] = os.pathsep.join([str(tools), str(Path(options.go).parent), str(Path(env['JAVA_HOME']) / 'bin'), env.get('PATH', '')])
    def run(command):
        subprocess.run(command, cwd=SOURCE, env=env, check=True)
    run([options.go, 'mod', 'download'])
    run([options.go, 'mod', 'verify'])
    run([options.go, 'install', 'golang.org/x/mobile/cmd/gomobile'])
    run([options.go, 'install', 'golang.org/x/mobile/cmd/gobind'])
    gomobile = str(tools / ('gomobile.exe' if os.name == 'nt' else 'gomobile'))
    run([gomobile, 'init'])
    run([gomobile, 'bind', '-target=android/arm64', '-androidapi', '26', '-o', str(staging), '.'])
    # A failed build cannot replace a previous working library.
    shutil.copyfile(staging, output)
    print(f'Native library built: {output}')
    print('Build the Android app and run ExtensionRuntimeTest after changing the engine.')
    return 0


if __name__ == '__main__':
    sys.exit(main())
