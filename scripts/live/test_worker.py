"""Run with the worker interpreter from the model directory."""
import base64
import http.client
import json
import signal
import socket
import subprocess
import sys
import tempfile
from pathlib import Path
from unittest.mock import Mock

import numpy as np
from scipy.signal import resample_poly


def test_speak_options():
    from worker import Speech

    speech = Speech.__new__(Speech)
    speech.tts = Mock()
    speech.tts.create.return_value = np.zeros(1, dtype=np.float32), 24000
    for options, voice, speed in [
        ({}, 'pf_dora', 1.0),
        ({'voice': 'pm_alex', 'speed': 0.75}, 'pm_alex', 0.75),
        ({'voice': 'pm_santa', 'speed': 1.5}, 'pm_santa', 1.5),
        ({'voice': ['pm_alex'], 'speed': 1.2}, 'pf_dora', 1.2),
        ({'voice': 'af_bella', 'speed': 0.74}, 'pf_dora', 1.0),
        ({'voice': 'pm_santa', 'speed': '1.2'}, 'pm_santa', 1.0),
        ({'voice': 'pm_alex', 'speed': 1.51}, 'pm_alex', 1.0),
    ]:
        speech.speak('Oi', **options)
        speech.tts.create.assert_called_with('Oi', voice=voice, speed=speed, lang='pt-br')


def test_worker():
    with tempfile.TemporaryDirectory() as directory, socket.socket(socket.AF_UNIX) as listener:
        address = directory + '/live.sock'
        listener.bind(address)
        listener.listen()
        fd = listener.fileno()
        code = (
            f'import os, sys; os.dup2({fd}, 3); sys.path.insert(0, sys.argv[1]); '
            'import worker; worker.Worker.timeout = 1; worker.main()'
        )
        process = subprocess.Popen([sys.executable, '-B', '-c', code, str(Path(__file__).parent.resolve())],
                                   pass_fds=(fd,))

        def post(route, payload, status=200):
            with socket.socket(socket.AF_UNIX) as client:
                client.settimeout(30)
                client.connect(address)
                conn = http.client.HTTPConnection('localhost')
                conn.sock = client
                conn.request('POST', '/api/live/' + route, json.dumps(payload))
                response = conn.getresponse()
                result = json.loads(response.read())
                assert response.status == status, response.status
                if status != 200:
                    assert result['error']
                return result

        try:
            assert post('start', {}) == {'ready': True}
            post('speak', {'text': 'a' * 401}, 400)
            post('speak', {'text': 'Oi', 'lang': 'en'}, 400)
            post('speak', {'voice': 'pm_alex'}, 400)
            assert post('speak', {'text': 'Olá', 'voice': 'pm_santa', 'speed': 1.2})['audio']
            def faber(speed):
                result = post('speak', {'text': 'Olá! Qual é a capital do Brasil?', 'voice': 'piper_faber', 'speed': speed})
                return np.frombuffer(base64.b64decode(result['audio'], validate=True), '<i2')
            slow, fast = faber(0.75), faber(1.5)
            assert 24000 < len(fast) < len(slow) <= 30 * 24000
            sample = resample_poly(slow.astype(np.float32), 2, 3).astype('<i2').tobytes()
            assert 'brasil' in post('listen', {'audio': base64.b64encode(sample).decode()})['text'].lower()
            post('listen', {'audio': '!!!!'}, 400)
            post('listen', {'audio': 'AA=='}, 400)
            post('listen', {'audio': base64.b64encode(bytes(640002)).decode()}, 400)
            audio = post('speak', {'text': 'Olá, qual é a capital do Brasil?'})['audio']
            pcm = np.frombuffer(base64.b64decode(audio, validate=True), '<i2')
            assert 24000 < len(pcm) <= 30 * 24000
            sample = resample_poly(pcm.astype(np.float32), 2, 3).astype('<i2').tobytes()
            speech = base64.b64encode(sample + bytes(32000) + sample).decode()
            assert post('listen', {'audio': speech})['text'].lower().count('brasil') == 2
            silence = base64.b64encode(bytes(640000)).decode()
            assert post('listen', {'audio': silence}) == {'text': ''}
            assert process.wait(timeout=5) == 0
            assert listener.getsockopt(socket.SOL_SOCKET, socket.SO_ACCEPTCONN)
        finally:
            if process.poll() is None:
                process.kill()
                process.wait()


def test_worker_discards_cancelled_request_and_exits_on_stuck_inference():
    with tempfile.TemporaryDirectory() as directory, socket.socket(socket.AF_UNIX) as listener:
        address = directory + '/live.sock'
        listener.bind(address)
        listener.listen()
        fd = listener.fileno()
        code = f'''
import os, signal, sys
os.dup2({fd}, 3)
sys.path.insert(0, sys.argv[1])
import worker

class Speech:
    def speak(self, text):
        if text == 'cancelado':
            os._exit(99)
        signal.pause()

worker.Speech = Speech
worker.Handler.inference_seconds = 0.1
worker.main()
'''
        with socket.socket(socket.AF_UNIX) as cancelled:
            cancelled.connect(address)
            body = b'{"text":"cancelado"}'
            head = f'POST /api/live/speak HTTP/1.0\r\nContent-Length: {len(body)}\r\n\r\n'.encode()
            cancelled.sendall(head + body)

        process = subprocess.Popen([sys.executable, '-B', '-c', code, str(Path(__file__).parent.resolve())],
                                   pass_fds=(fd,))
        try:
            with socket.socket(socket.AF_UNIX) as client:
                client.settimeout(10)
                client.connect(address)
                conn = http.client.HTTPConnection('localhost')
                conn.sock = client
                conn.request('POST', '/api/live/start', '{}')
                assert conn.getresponse().read() == b'{"ready": true}'

            with socket.socket(socket.AF_UNIX) as client:
                client.settimeout(10)
                client.connect(address)
                conn = http.client.HTTPConnection('localhost')
                conn.sock = client
                conn.request('POST', '/api/live/speak', '{"text":"travado"}')
                assert client.recv(1) == b''
            assert process.wait(timeout=5) == -signal.SIGALRM
            assert listener.getsockopt(socket.SOL_SOCKET, socket.SO_ACCEPTCONN)
        finally:
            if process.poll() is None:
                process.kill()
                process.wait()


if __name__ == '__main__':
    test_speak_options()
    test_worker()
    test_worker_discards_cancelled_request_and_exits_on_stuck_inference()
