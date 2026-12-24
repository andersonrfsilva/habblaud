import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, describe, expect, it } from 'vitest';
import { CommandCodeSettings } from './settings';

const dirs: string[] = [];
afterEach(() => {
  for (const d of dirs.splice(0)) rmSync(d, { recursive: true, force: true });
});
const file = () => {
  const d = mkdtempSync(join(tmpdir(), 'commandcode-settings-'));
  dirs.push(d);
  return join(d, 'sub', 'commandcode.json');
};

describe('CommandCodeSettings (Configurações › Retenção zero do Command Code)', () => {
  it('desligada sem arquivo; ligar grava e sobrevive a um novo load', () => {
    const f = file();
    const a = new CommandCodeSettings(f);
    a.load();
    expect(a.zdr).toBe(false);
    a.setZdr(true);
    expect(JSON.parse(readFileSync(f, 'utf8'))).toEqual({ version: 1, zdr: true });
    const b = new CommandCodeSettings(f);
    b.load();
    expect(b.zdr).toBe(true);
  });

  it('arquivo ilegível ou com valor que não é true: desligada', () => {
    const f = file();
    new CommandCodeSettings(f).setZdr(false);
    writeFileSync(f, '{ quebrado');
    const a = new CommandCodeSettings(f);
    a.load();
    expect(a.zdr).toBe(false);
    writeFileSync(f, JSON.stringify({ zdr: 'sim' }));
    a.load();
    expect(a.zdr).toBe(false);
  });
  it('guarda o catálogo sem perder o zdr', () => {
    const f = file();
    new CommandCodeSettings(f).setZdr(true);
    const a = new CommandCodeSettings(f);
    a.load();
    a.setCatalog({ models: ['a/b', 'x'.repeat(201), ...Array.from({ length: 1100 }, (_, i) => `m${i}`)], nonZdrModels: ['a/b'] });
    const b = new CommandCodeSettings(f);
    b.load();
    expect(b.zdr).toBe(true);
    expect(b.models).toHaveLength(1000);
    expect(b.nonZdrModels).toEqual(['a/b']);
    b.setZdr(false);
    const c = new CommandCodeSettings(f);
    c.load();
    expect(c.nonZdrModels).toEqual(['a/b']);
  });
});
