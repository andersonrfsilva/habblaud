import importlib.util
import json
import os
from pathlib import Path
import re
import selectors
import signal
import subprocess
import sys
import threading
import tempfile
import time
import xml.etree.ElementTree as ET
import uuid


class Interrupted(Exception):
    pass


def interrupt(signum, frame):
    raise Interrupted(f'Interrupted by signal {signum}')


def drain(stream):
    while stream.read(4096):
        pass


REQUIRED_APP = {
    'FixtureUiInstrumentedTest', 'FixtureFilesInstrumentedTest', 'HttpLoginInstrumentedTest',
    'NotificationPrivacyInstrumentedTest', 'StatusLineInstrumentedTest',
}
REQUIRED_SHARED = {
    'PersistenceInstrumentedTest', 'ConversationEpochInstrumentedTest',
    'LastSessionOrderInstrumentedTest', 'AvatarCacheInstrumentedTest',
    'SessionCookieStoreTest', 'LocalStateStoreTest',
    'PersistenceFailureInstrumentedTest', 'AlertWatcherInstrumentedTest',
}
# Rodada verde de 2026-12-17: ~3 min de testes; o resto é build e instalação. Passou disso, travou.
GRADLE_TIMEOUT = 40 * 60


def fresh(files, started):
    return [file for file in files if file.stat().st_mtime >= started]


def validate_results(files) -> tuple[int, int, int]:
    suites = []
    for file in files:
        root = ET.parse(file).getroot()
        if root.tag not in ('testsuite', 'testsuites'):
            raise RuntimeError('Unexpected Android test XML format')
        suites.extend([root] if root.tag == 'testsuite' else root.findall('.//testsuite'))
    tests = sum(int(s.attrib['tests']) for s in suites)
    failures = sum(int(s.attrib['failures']) for s in suites)
    errors = sum(int(s.attrib['errors']) for s in suites)
    executed = {
        case.get('classname', '').rsplit('.', 1)[-1]
        for suite in suites for case in suite.iter('testcase')
        if case.find('skipped') is None
    }
    missing = sorted((REQUIRED_APP | REQUIRED_SHARED) - executed)
    if not suites or tests <= 0 or failures or errors or missing:
        raise RuntimeError(
            f'Android test XML does not meet acceptance criteria: '
            f'{tests} tests, {failures} failures, {errors} errors; missing classes: {missing}'
        )
    return tests, failures, errors


def wait_for_gradle(gradle, fixture, timeout):
    deadline = time.monotonic() + timeout
    while gradle.poll() is None:
        if fixture.poll() is not None:
            raise RuntimeError('Fixture exited during tests')
        if time.monotonic() >= deadline:
            raise RuntimeError(f'Instrumented tests exceeded {timeout} s; stopping Gradle and the test packages')
        time.sleep(0.5)


def self_test():
    def write_suite(path, classes, *, skipped=None, failures=0):
        suite = ET.Element('testsuite', tests=str(len(classes)), failures=str(failures), errors='0')
        for name in sorted(classes):
            case = ET.SubElement(suite, 'testcase', classname=f'br.com.xlinx.habblaud.{name}')
            if name == skipped:
                ET.SubElement(case, 'skipped')
        ET.ElementTree(suite).write(path)

    def expect_rejection(files, message):
        try:
            validate_results(files)
        except RuntimeError as error:
            assert message in str(error), str(error)
        else:
            raise AssertionError(f'Expected rejection: {message}')

    with tempfile.TemporaryDirectory() as directory:
        app = Path(directory) / 'app.xml'
        shared = Path(directory) / 'shared.xml'
        files = [app, shared]
        write_suite(app, REQUIRED_APP)
        write_suite(shared, REQUIRED_SHARED)
        assert validate_results(files) == (len(REQUIRED_APP) + len(REQUIRED_SHARED), 0, 0)

        write_suite(app, REQUIRED_APP, skipped='FixtureUiInstrumentedTest')
        expect_rejection(files, 'FixtureUiInstrumentedTest')

        write_suite(app, REQUIRED_APP - {'HttpLoginInstrumentedTest'})
        expect_rejection(files, 'HttpLoginInstrumentedTest')

        write_suite(app, REQUIRED_APP, failures=1)
        expect_rejection(files, '1 failures')

        write_suite(app, REQUIRED_APP)
        started = time.time()
        for file in files:
            os.utime(file, (started - 60, started - 60))
        current = fresh(files, started)
        assert not current
        expect_rejection(current, '0 tests')

    stuck = subprocess.Popen(['sleep', '30'])
    alive = subprocess.Popen(['sleep', '30'])
    try:
        try:
            wait_for_gradle(stuck, alive, 0.2)
        except RuntimeError as error:
            assert 'exceeded' in str(error), str(error)
        else:
            raise AssertionError('Expected timeout')
        alive.kill(); alive.wait()
        try:
            wait_for_gradle(stuck, alive, 30)
        except RuntimeError as error:
            assert 'Fixture exited' in str(error), str(error)
        else:
            raise AssertionError('Expected fixture exit')
    finally:
        for process in (stuck, alive):
            process.kill()
            process.wait()

    print('self-test ok')
    return 0


def main():
    if sys.argv[1:] == ['--self-test']:
        return self_test()
    guard = subprocess.run(['bash', str(Path(__file__).with_name('device-guard.sh')), 'android'], check=False)
    if guard.returncode:
        return guard.returncode

    for sig in (signal.SIGINT, signal.SIGTERM):
        signal.signal(sig, interrupt)

    fixture = None
    gradle = None
    reverses = []
    succeeded = False
    files_fixtures = []
    files_workspace = tempfile.TemporaryDirectory(prefix='zaplaud-files-ci-')
    try:
        fixture = subprocess.Popen(
            ['npx', 'tsx', 'scripts/android-smoke.ts', '--port', '14748',
             '--allow', 'terminal,permissions,messages'],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
            start_new_session=True,
        )
        selector = selectors.DefaultSelector()
        selector.register(fixture.stdout, selectors.EVENT_READ)
        deadline = time.monotonic() + 60
        buffer = b''
        port = None
        while port is None:
            remaining = deadline - time.monotonic()
            if remaining <= 0 or not selector.select(remaining):
                raise RuntimeError('Fixture readiness timed out')
            chunk = os.read(fixture.stdout.fileno(), 4096)
            if not chunk:
                raise RuntimeError('Fixture exited before readiness')
            buffer += chunk
            if len(buffer) > 65536:
                raise RuntimeError('Fixture readiness output exceeded limit')
            while b'\n' in buffer:
                line, buffer = buffer.split(b'\n', 1)
                try:
                    ready = json.loads(line)
                except (ValueError, UnicodeDecodeError):
                    continue
                if not isinstance(ready, dict) or ready.get('ready') is not True:
                    continue
                if ready.get('url') != 'http://127.0.0.1:14748':
                    raise RuntimeError('Invalid fixture URL')
                local_url = ready.get('localUrl')
                match = re.fullmatch(r'http://127\.0\.0\.1:([0-9]+)', local_url) if isinstance(local_url, str) else None
                if not match or not 1 <= int(match.group(1)) <= 65535:
                    raise RuntimeError('Invalid fixture local URL')
                port = int(match.group(1))
                break
        selector.close()
        threading.Thread(target=drain, args=(fixture.stdout,), daemon=True).start()
        print(f'Fixture ready; local port: {port}', flush=True)
        if fixture.poll() is not None:
            raise RuntimeError('Fixture exited after readiness')
        for value in dict.fromkeys((14748, port)):
            subprocess.run(['adb', 'reverse', f'tcp:{value}', f'tcp:{value}'], check=True)
            reverses.append(value)
        print('Reverse mappings established:', flush=True)
        subprocess.run(['adb', 'reverse', '--list'], check=True)
        spec = importlib.util.spec_from_file_location('files_fixture', Path(__file__).with_name('android-files-instrumented.py'))
        files_fixture = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(files_fixture)
        workspace = Path(files_workspace.name)
        (workspace / 'documentos').mkdir()
        files_name = f'aceitacao-{uuid.uuid4().hex}.txt'
        (workspace / 'documentos' / files_name).write_bytes('Arquivo fictício de aceitação.\n'.encode())
        for allow in ('terminal,messages,permissions', 'messages,permissions'):
            child, origin, files_port = files_fixture.start_fixture(workspace, allow)
            files_fixtures.append((child, origin))
            subprocess.run(['adb', 'reverse', f'tcp:{files_port}', f'tcp:{files_port}'], check=True)
            reverses.append(files_port)
        started = time.time()
        gradle = subprocess.Popen([
            './gradlew', '--max-workers=4', '--continue', ':shared:connectedAndroidDeviceTest', ':app:connectedDebugAndroidTest',
            '-Pandroid.testInstrumentationRunnerArguments.fixture=true',
            f'-Pandroid.testInstrumentationRunnerArguments.fixtureLocalPort={port}',
            f'-Pandroid.testInstrumentationRunnerArguments.filesOrigin={files_fixtures[0][1]}',
            f'-Pandroid.testInstrumentationRunnerArguments.filesDeniedOrigin={files_fixtures[1][1]}',
            f'-Pandroid.testInstrumentationRunnerArguments.filesName={files_name}',
        ], cwd='android', start_new_session=True)
        wait_for_gradle(gradle, fixture, GRADLE_TIMEOUT)
        if gradle.returncode:
            return gradle.returncode
        if fixture.poll() is not None:
            raise RuntimeError('Fixture exited during tests')
        files = list(Path('android/app/build/outputs/androidTest-results/connected').rglob('*.xml'))
        files.extend(Path('android/shared/build/outputs').rglob('TEST-*.xml'))
        tests, failures, errors = validate_results(fresh(files, started))
        print(f'Android test results: {tests} tests, {failures} failures, {errors} errors')
        succeeded = True
        return 0
    finally:
        if gradle is not None and gradle.poll() is None:
            # Matar o Gradle não para a instrumentação no aparelho.
            for package in ('br.com.xlinx.habblaud', 'br.com.xlinx.habblaud.test', 'br.com.xlinx.habblaud.shared.test'):
                try:
                    subprocess.run(['adb', 'shell', 'am', 'force-stop', package], check=False, timeout=30)
                except subprocess.TimeoutExpired:
                    print(f'adb force-stop {package} timed out', file=sys.stderr)
            os.killpg(gradle.pid, signal.SIGTERM)
            gradle.wait()
        if not succeeded:
            try:
                diagnostics = Path('android/build/instrumented-diagnostics')
                diagnostics.mkdir(parents=True, exist_ok=True)
                with (diagnostics / 'logcat.txt').open('w') as logcat:
                    result = subprocess.run(
                        ['adb', 'logcat', '-b', 'all', '-d', '-v', 'threadtime'],
                        stdout=logcat, stderr=subprocess.STDOUT, timeout=30, check=False,
                    )
                if result.returncode:
                    print(f'Failed to collect full logcat: adb exited {result.returncode}', file=sys.stderr)
            except (OSError, subprocess.TimeoutExpired) as error:
                print(f'Failed to collect full logcat: {error}', file=sys.stderr)
        for value in reversed(reverses):
            subprocess.run(['adb', 'reverse', '--remove', f'tcp:{value}'], check=False)
        if fixture is not None:
            fixture.stdin.close()
            try:
                fixture.wait(timeout=10)
            except subprocess.TimeoutExpired:
                os.killpg(fixture.pid, signal.SIGTERM)
                try:
                    fixture.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    os.killpg(fixture.pid, signal.SIGKILL)
                    fixture.wait()
        for child, _ in reversed(files_fixtures):
            files_fixture.stop_fixture(child)
        files_workspace.cleanup()


if __name__ == '__main__':
    try:
        sys.exit(main())
    except (Interrupted, RuntimeError, OSError, subprocess.SubprocessError, ET.ParseError, KeyError, ValueError) as error:
        print(f'Instrumented CI failed: {error}', file=sys.stderr)
        sys.exit(1)
