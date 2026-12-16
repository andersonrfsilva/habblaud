import base64
import json
import logging
import select
import signal
import socket
from http.server import BaseHTTPRequestHandler
from socketserver import UnixStreamServer

import numpy as np
import onnxruntime as ort
import sherpa_onnx as sh
from kokoro_onnx import Kokoro
from piper_tts import PiperConfig, PiperVoice, SynthesisConfig
from scipy.signal import resample_poly


class Speech:
    def __init__(self):
        cfg = sh.VadModelConfig()
        cfg.sample_rate = 16000
        cfg.silero_vad.model = 'silero_vad.onnx'
        cfg.silero_vad.min_silence_duration = 0.5
        cfg.silero_vad.min_speech_duration = 0.2
        if not cfg.validate():
            raise RuntimeError('Configuração inválida do Silero')
        self.vad = sh.VoiceActivityDetector(cfg, buffer_size_in_seconds=30)
        self.asr = sh.OfflineRecognizer.from_transducer(
            encoder='encoder.int8.onnx', decoder='decoder.int8.onnx',
            joiner='joiner.int8.onnx', tokens='tokens.txt',
            model_type='nemo_transducer', num_threads=4,
        )
        options = ort.SessionOptions()
        options.intra_op_num_threads = 4
        options.inter_op_num_threads = 1
        options.add_session_config_entry('session.intra_op.allow_spinning', '0')
        session = ort.InferenceSession('kokoro-v1.0.int8.onnx', sess_options=options,
                                       providers=['CPUExecutionProvider'])
        self.tts = Kokoro.from_session(session, 'voices-v1.0.bin')
        self.options = options
        self.faber = None

    def listen(self, pcm):
        samples = np.frombuffer(pcm, '<i2').astype(np.float32)
        samples /= 32768
        self.vad.reset()
        for i in range(0, len(samples), 512):
            self.vad.accept_waveform(samples[i:i + 512])
        self.vad.flush()
        if self.vad.empty():
            return ''
        parts = []
        while not self.vad.empty():
            parts.append(self.vad.front.samples)
            self.vad.pop()
        stream = self.asr.create_stream()
        # OfflineStream accepts exactly one waveform, even across pauses.
        stream.accept_waveform(16000, parts[0] if len(parts) == 1 else np.concatenate(parts, dtype=np.float32))
        self.asr.decode_stream(stream)
        return stream.result.text.strip()

    def speak(self, text, voice='pf_dora', speed=1.0):
        if type(speed) not in (int, float) or not 0.75 <= speed <= 1.5:
            speed = 1.0
        if voice == 'piper_faber':
            if self.faber is None:
                with open('pt_BR-faber-medium.onnx.json', encoding='utf-8') as config:
                    settings = PiperConfig.from_dict(json.load(config))
                session = ort.InferenceSession('pt_BR-faber-medium.onnx', sess_options=self.options,
                                               providers=['CPUExecutionProvider'])
                self.faber = PiperVoice(session=session, config=settings)
            synthesis = SynthesisConfig(length_scale=1 / speed)
            chunks = []
            samples = 0
            for chunk in self.faber.synthesize(text, syn_config=synthesis):
                samples += len(chunk.audio_float_array)
                if samples > 30 * self.faber.config.sample_rate:
                    return None
                chunks.append(chunk.audio_float_array)
            if not samples:
                raise RuntimeError('Áudio inválido')
            # Faber gera 22,05 kHz; o Live reproduz PCM mono a 24 kHz.
            rate = 24000
            wav = resample_poly(np.concatenate(chunks) if len(chunks) > 1 else chunks[0],
                                rate, self.faber.config.sample_rate)
        else:
            if voice not in ('pf_dora', 'pm_alex', 'pm_santa'):
                voice = 'pf_dora'
            wav, rate = self.tts.create(text, voice=voice, speed=speed, lang='pt-br')
        if len(wav) > 30 * 24000:
            return None
        if rate != 24000 or not len(wav) or not np.isfinite(wav).all():
            raise RuntimeError('Áudio inválido')
        pcm = (np.clip(wav, -1, 1) * 32767).astype('<i2')
        return base64.b64encode(pcm).decode('ascii')


class Handler(BaseHTTPRequestHandler):
    timeout = 10
    inference_seconds = 40

    def log_message(self, *args):
        # Request lines and parser errors can contain private data.
        pass

    def reply(self, status, payload):
        data = json.dumps(payload, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def send_error(self, code, message=None, explain=None):
        self.reply(code, {'error': 'Requisição HTTP inválida.'})

    def do_POST(self):
        try:
            result = self.process()
        except Exception:
            result = 500, {'error': 'Falha ao processar voz.'}
        if result is not None:
            self.reply(*result)

    def process(self):
        invalid = 400, {'error': 'Requisição de voz inválida.'}
        if self.path not in ('/api/live/start', '/api/live/listen', '/api/live/speak'):
            return 404, {'error': 'Rota desconhecida.'}
        if 'Transfer-Encoding' in self.headers or len(self.headers.get_all('Content-Length', [])) != 1:
            return invalid
        try:
            size = int(self.headers['Content-Length'])
            if not 0 < size <= 1024 * 1024:
                return 413, {'error': 'Tamanho da requisição inválido.'}
            data = self.rfile.read(size)
            if len(data) != size:
                return invalid
            body = json.loads(data.decode())
            if not isinstance(body, dict):
                return invalid
            if self.path == '/api/live/start':
                return invalid if body else (200, {'ready': True})
            if self.path == '/api/live/listen':
                if body.keys() != {'audio'} or not isinstance(body['audio'], str):
                    return invalid
                pcm = base64.b64decode(body['audio'], validate=True)
                if not pcm or len(pcm) % 2 or len(pcm) > 20 * 16000 * 2:
                    return invalid
            else:
                if not body.keys() <= {'text', 'voice', 'speed'} or not isinstance(body.get('text'), str):
                    return invalid
                text = body['text']
                if not text.strip() or len(text) > 400 or '\0' in text:
                    return invalid
                text.encode()  # Reject unpaired JSON surrogates before native phonemization.
        except (ValueError, RecursionError):
            return invalid
        peer = select.poll()
        peer.register(self.connection, select.POLLRDHUP)
        if peer.poll(0):
            return None
        # SIGALRM encerra o processo mesmo se a inferência nativa travar. O socket é do systemd.
        signal.setitimer(signal.ITIMER_REAL, self.inference_seconds)
        try:
            if self.path == '/api/live/listen':
                return 200, {'text': self.server.speech.listen(pcm)}
            audio = self.server.speech.speak(**body)
        finally:
            signal.setitimer(signal.ITIMER_REAL, 0)
        if audio is None:
            return 422, {'error': 'A fala ultrapassa 30 segundos.'}
        return 200, {'audio': audio}


class Worker(UnixStreamServer):
    timeout = 300
    idle = False

    def handle_timeout(self):
        self.idle = True

    def handle_error(self, request, client_address):
        # Never print tracebacks containing request data on disconnect.
        pass


def main():
    logging.disable(logging.CRITICAL)
    signal.signal(signal.SIGALRM, signal.SIG_DFL)
    with Worker('', Handler, bind_and_activate=False) as server:
        server.socket.close()
        server.socket = socket.socket(fileno=3)
        if server.socket.family != socket.AF_UNIX or server.socket.type != socket.SOCK_STREAM:
            raise RuntimeError('O descritor 3 deve ser um socket UNIX de fluxo.')
        server.speech = Speech()
        while not server.idle:
            server.handle_request()


if __name__ == '__main__':
    main()
