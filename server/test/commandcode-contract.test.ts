import { describe, expect, it } from 'vitest';
import { missingContract, type Contract } from '../../scripts/commandcode-contract';

// Amostra no formato minificado do bundle: objeto `cmd`, emissão de eventos e o trecho do beforeToolCall.
const bundle = [
  'return{name:e.name,cwd:o,exec:Be,hooks:__name(n=>n,"hooks"),addTool:x,sendUserMessage:__name((n)=>n,"sendUserMessage")}',
  'const n=await a.beforeToolCall({...e},o);if(n.result)return{result:n.result}',
  'emit({type:"run_start"})',
].join(';');
const wanted: Contract = { methods: ['cwd', 'exec', 'sendUserMessage'], hooks: ['beforeToolCall'], events: ['run_start'], models: ['a/b'] };

describe('missingContract', () => {
  it('não acusa nada quando está tudo presente', () => {
    expect(missingContract(bundle, wanted)).toEqual([]);
  });

  it('acusa o evento que sumiu', () => {
    expect(missingContract(bundle.replace('"run_start"', '"run_begin"'), wanted)).toEqual(['evento run_start']);
  });

  it('acusa o método renomeado no objeto `cmd`, mesmo que o nome sobre em outro ponto do bundle', () => {
    const renamed = bundle.replace('sendUserMessage:', 'sendMessage:') + ' '.repeat(10_000) + ';x={sendUserMessage:1}';
    expect(missingContract(renamed, wanted)).toEqual(['método sendUserMessage']);
  });

  it('acusa a lista de modelos vazia', () => {
    expect(missingContract(bundle, { ...wanted, models: [] })).toEqual(['nenhum modelo em `--list-models`']);
  });
});
