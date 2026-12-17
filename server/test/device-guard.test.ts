import { spawnSync } from 'node:child_process';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';

const guard = join(import.meta.dirname, '../../scripts/device-guard.sh');
const base = Object.fromEntries(Object.entries(process.env).filter(([k]) => !k.startsWith('ZAPLAUD_') && k !== 'ANDROID_SERIAL' && k !== 'GITHUB_ACTIONS'));
const run = (target: string, env: Record<string, string> = {}) => spawnSync('bash', [guard, target], { env: { ...base, ...env }, encoding: 'utf8' }).status;
const ok = { ZAPLAUD_TESTE_AUTORIZADO: '1' };

describe('scripts/device-guard.sh', () => {
  it('sem autorização bloqueia com 3', () => expect(run('xvfb')).toBe(3));
  it('no GitHub Actions libera mesmo sem autorização nem serial', () => expect(run('android', { GITHUB_ACTIONS: 'true' })).toBe(0));
  it('android autorizado sem ANDROID_SERIAL bloqueia (o Gradle rodaria em todos os aparelhos)', () => expect(run('android', ok)).toBe(3));
  it('android autorizado num emulador libera', () => expect(run('android', { ...ok, ANDROID_SERIAL: 'emulator-5554' })).toBe(0));
  it('aparelho físico só com ZAPLAUD_APARELHO_FISICO igual ao serial', () => {
    expect(run('android', { ...ok, ANDROID_SERIAL: 'R5CX123' })).toBe(3);
    expect(run('android', { ...ok, ANDROID_SERIAL: 'R5CX123', ZAPLAUD_APARELHO_FISICO: 'R5CX123' })).toBe(0);
    expect(run('android', { ...ok, ANDROID_SERIAL: 'R5CX123', ZAPLAUD_APARELHO_FISICO: 'outro' })).toBe(3);
  });
  it('android-emulator autorizado libera sem serial', () => expect(run('android-emulator', ok)).toBe(0));
  it('alvo desconhecido sai com 2', () => expect(run('celular', ok)).toBe(2));
});
