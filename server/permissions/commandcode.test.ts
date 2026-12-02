// Pedidos do Command Code (mod/habblaud-commandcode) no registro de permissões: o agente pela sessão entre os agentes
// do Command Code, títulos com as ferramentas dele, decisão pelo long-poll e retirada pelo mod ({behavior: 'terminal'}).
// Dados sintéticos.
import { describe, expect, it } from 'vitest';
import { setQuiet } from '../log';
import { NameStore } from '../model/names';
import { Office } from '../model/office';
import { PermissionRegistry, type RegisterResult, type WaitResult } from './registry';

setQuiet(true);

const SESSION = '7e254e8f-d04e-2405-4252-ec5722147de3';
const MAIN = `commandcode:${SESSION}`;
const OMP = '.omp:0199b0c0-1234-7abc-8def-0123456789ab';

function setup() {
  let permissions: PermissionRegistry | undefined;
  const office = new Office({
    names: new NameStore(null),
    version: 't',
    startedAt: 0,
    accounts: () => [],
    sources: () => [],
    accountName: () => undefined,
    permissions: () => permissions?.snapshot() ?? new Map(),
    now: () => 1_000_000,
  });
  office.addMain({ id: MAIN, provider: 'commandcode', account: '.commandcode', sessionId: SESSION, cwd: '/p/cmd', role: 'Agente principal', startedAt: 0, status: 'working' });
  office.addMain({ id: OMP, provider: 'omp', account: '.omp', sessionId: '0199b0c0-1234-7abc-8def-0123456789ab', cwd: '/p/cmd', role: 'Agente principal', startedAt: 0, status: 'working' });
  permissions = new PermissionRegistry({ office, viewers: () => 1, transcriptPathOf: () => undefined, now: () => 1_000_000 });
  return { office, registry: permissions };
}

const input = (over: Record<string, unknown> = {}) => ({
  provider: 'commandcode', session_id: SESSION, tool_name: 'shell_command', tool_input: { command: 'npm test' }, cwd: '/p/cmd', timeout_ms: 120_000, ...over,
});

function registered(r: RegisterResult): string {
  if ('skip' in r) throw new Error(`pulou: ${r.skip}`);
  return r.id;
}

describe('PermissionRegistry: pedidos do Command Code', () => {
  it('registra no agente certo com o título no vocabulário do Habblaud e entrega a decisão', async () => {
    const { office, registry } = setup();
    const id = registered(registry.register(input()));
    const a = office.commit().snapshot.agents.find((x) => x.id === MAIN)!;
    expect(a.permission).toMatchObject({ id, provider: 'commandcode', tool: 'shell_command', title: 'Bash(npm test)' });
    expect(a.waitingFor).toBe('aprovar um comando');
    expect(registry.decide(id, { behavior: 'allow', suggestion: 0 })).toBe('unsupported');
    const w = registry.wait(id, 10_000)!;
    expect(registry.decide(id, { behavior: 'allow' })).toBe('ok');
    expect(await w.result).toEqual({ status: 'decided', behavior: 'allow' } satisfies WaitResult);
  });

  it('retirado pelo terminal: o pedido sai como released/terminal', async () => {
    const { office, registry } = setup();
    const id = registered(registry.register(input({ tool_name: 'write_file', tool_input: { file_path: '/p/cmd/a.txt', content: 'x' } })));
    const w = registry.wait(id, 10_000)!;
    expect(registry.decide(id, { behavior: 'terminal' })).toBe('ok');
    expect(await w.result).toMatchObject({ status: 'released', reason: 'terminal' });
    expect(office.commit().snapshot.agents.find((x) => x.id === MAIN)!.permission).toBeUndefined();
  });

  it('sessão desconhecida ou de outro provedor: unknown-session', () => {
    const { registry } = setup();
    expect(registry.register(input({ session_id: '00000000-0000-0000-0000-000000000000' }))).toEqual({ skip: 'unknown-session' });
    expect(registry.register(input({ session_id: '0199b0c0-1234-7abc-8def-0123456789ab' }))).toEqual({ skip: 'unknown-session' });
    expect(registry.register({ provider: 'omp', session_id: SESSION, tool_name: 'bash', tool_input: {} })).toEqual({ skip: 'unknown-session' });
  });
});
