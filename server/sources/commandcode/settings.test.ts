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

  it('sugestões: ligadas por padrão, teto de 500 por dia que sobrevive ao reinício e vira com o dia', () => {
    const f = file();
    let now = new Date(2026, 0, 1, 23).getTime();
    const open = () => {
      const s = new CommandCodeSettings(f, () => now);
      s.load();
      return s;
    };
    const a = open();
    expect([a.suggestions, a.suggestionsBlocked]).toEqual([true, undefined]);
    for (let i = 0; i < 500; i++) expect(a.takeSuggestion()).toBe(true);
    expect([a.takeSuggestion(), a.suggestionsBlocked]).toEqual([false, 'limit']);
    expect([open().takeSuggestion(), open().suggestionsBlocked]).toEqual([false, 'limit']);
    now += 2 * 3_600_000;
    expect([open().suggestionsBlocked, open().takeSuggestion()]).toEqual([undefined, true]);
    const b = open();
    b.suggestionResult('zdr');
    expect(b.suggestionsBlocked).toBe('zdr');
    b.suggestionResult();
    expect(b.suggestionsBlocked).toBeUndefined();
    b.setSuggestions(false);
    expect([open().suggestions, open().takeSuggestion()]).toEqual([false, false]);
    writeFileSync(f, '{ quebrado');
    expect(open().takeSuggestion()).toBe(false);
  });

  it('modelo escolhido: o preço visto vira teto e só o dono o muda', () => {
    const f = file();
    const open = () => {
      const s = new CommandCodeSettings(f);
      s.load();
      return s;
    };
    const a = open();
    expect(a.suggestionRequest()).toBe(true);
    a.setSuggestModels([{ id: 'a/b', input: 1, output: 2 }]);
    expect(a.chooseSuggestModel({ id: 'a/c', input: 1, output: 2 })).toBe('unlisted');
    expect(a.chooseSuggestModel({ id: 'a/b', input: 1, output: 3 })).toBe('price');
    expect(a.suggestionRequest()).toBe(true);
    a.suggestionResult('price');
    expect(a.chooseSuggestModel({ id: 'a/b', input: 1, output: 2 })).toBe('ok');
    expect(a.suggestionsBlocked).toBeUndefined();
    const request = { model: 'a/b', maxInput: 1, maxOutput: 2 };
    for (const price of [5, 0.5]) {
      a.setSuggestModels([{ id: 'a/b', input: price, output: price }]);
      expect(open().suggestionRequest()).toEqual(request);
    }
    expect(open().suggestions).toBe(true);
    writeFileSync(f, JSON.stringify({ suggestionsModel: { id: 'a/b', input: -1, output: 2 } }));
    expect([open().suggestions, open().takeSuggestion()]).toEqual([false, false]);
  });
});
