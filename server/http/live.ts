import { request, type IncomingMessage, type ServerResponse } from 'node:http';
import { once } from 'node:events';
import { tr } from '../../shared/i18n';
import { HttpError, readJson, sendJson } from './app';

const INPUT_BYTES = 16_000 * 2 * 20;
const OUTPUT_BYTES = 24_000 * 2 * 30;
let active = 0;

function pcm(audio: unknown, max: number): boolean {
  if (typeof audio !== 'string' || !audio || audio.length % 4 || /[^A-Za-z0-9+/]/.test(audio.replace(/={1,2}$/, ''))) return false;
  const size = Buffer.byteLength(audio, 'base64');
  return size <= max && size % 2 === 0;
}

function liveBody(path: string, body: unknown) {
  if (!body || typeof body !== 'object' || Array.isArray(body)) return null;
  const fields = Object.keys(body);
  if (path === '/api/live/start') return fields.length === 0 ? body : null;
  if (path === '/api/live/listen') return fields.length === 1 && 'audio' in body && pcm(body.audio, INPUT_BYTES) ? body : null;
  if (fields.some(key => key !== 'text' && key !== 'voice' && key !== 'speed')) return null;
  const { text, voice, speed } = body as Record<string, unknown>;
  if (typeof text !== 'string' || !text.trim() || [...text].length > 400) return null;
  return {
    text,
    voice: voice === 'pm_alex' || voice === 'pm_santa' || voice === 'piper_faber' ? voice : 'pf_dora',
    speed: typeof speed === 'number' && speed >= 0.75 && speed <= 1.5 ? speed : 1,
  };
}

export async function handleLive(req: IncomingMessage, res: ServerResponse, path: string): Promise<void> {
  const socketPath = process.env.HABBLAUD_LIVE_SOCKET;
  if (!socketPath?.startsWith('/')) throw new HttpError(503, tr('desligado'));
  if (active >= 2) throw new HttpError(429, tr('indisponível'));
  active++;
  const controller = new AbortController();
  const cancel = () => controller.abort();
  res.once('close', cancel);
  const timer = setTimeout(cancel, 45_000);
  try {
    const limit = path === '/api/live/listen' ? Math.ceil(INPUT_BYTES / 3) * 4 + 1024 : 8192;
    const body = await Promise.race([readJson(req, limit), once(controller.signal, 'abort').then(() => {
      throw new HttpError(408, tr('indisponível'));
    })]);
    const payload = liveBody(path, body);
    if (!payload) throw new HttpError(400, tr('pedido inválido'));
    const json = JSON.stringify(payload);
    const upstream = request({ socketPath, path, method: 'POST', agent: false, signal: controller.signal,
      headers: { 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(json) } });
    const response = once(upstream, 'response');
    upstream.end(json);
    const [reply] = await response as [IncomingMessage];
    // Um cancelamento depois dos cabeçalhos também emite erro no ClientRequest.
    upstream.on('error', err => reply.destroy(err));
    const status = reply.statusCode ?? 502;
    if (status !== 200) {
      reply.destroy();
      throw new HttpError(status >= 400 && status <= 599 ? status : 502, tr('indisponível'));
    }
    const max = path === '/api/live/speak' ? Math.ceil(OUTPUT_BYTES / 3) * 4 + 1024 : 16_384;
    const chunks: Buffer[] = [];
    let size = 0;
    for await (const chunk of reply) {
      size += chunk.length;
      if (size > max) throw new HttpError(502, tr('indisponível'));
      chunks.push(chunk);
    }
    const data = JSON.parse(Buffer.concat(chunks, size).toString('utf8'));
    if (path === '/api/live/start' && data?.ready === true) sendJson(res, 200, { ready: true });
    else if (path === '/api/live/listen' && typeof data?.text === 'string') sendJson(res, 200, { text: data.text });
    else if (path === '/api/live/speak' && pcm(data?.audio, OUTPUT_BYTES)) sendJson(res, 200, { audio: data.audio });
    else throw new HttpError(502, tr('indisponível'));
  } catch (err) {
    if (err instanceof HttpError) throw err;
    throw new HttpError(controller.signal.aborted ? 504 : 502, tr('indisponível'));
  } finally {
    clearTimeout(timer);
    res.off('close', cancel);
    active--;
  }
}
