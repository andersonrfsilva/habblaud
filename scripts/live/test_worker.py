"""Run with the worker interpreter from the model directory."""
import base64
import http.client
import json
import socket
import subprocess
import sys
import tempfile
from pathlib import Path

import numpy as np
from scipy.signal import resample_poly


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


if __name__ == '__main__':
    test_worker()
