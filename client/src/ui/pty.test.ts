import { expect, it, vi } from 'vitest';

vi.mock('./widgets', () => ({ createAccountChip: vi.fn(), updateAccountChip: vi.fn() }));
import { PtyPanel } from './pty';

it('mostra nome da sala e marca pty desaparecido como encerrado', () => {
  const info = { id: 'p', agentId: 'a', cwd: '/work/project', account: 'default' };
  const agent = { id: 'a', roomId: 'r', name: 'Alice' };
  const snapshot = { ptys: [info] };
  const panel = Object.create(PtyPanel.prototype);
  const actions = { render: vi.fn() };
  Object.assign(panel, {
    info, seen: false, link: 'live', external: null,
    ctx: { store: { snapshot, room: () => ({ name: 'Sala viva' }) }, agent: () => agent, account: () => undefined },
    nameEl: {}, roomEl: {}, stateEl: {}, accEl: {}, actions, tabs: { render() {} }, setMode() {},
  });
  panel.render();
  expect(panel.roomEl.textContent).toBe('Sala viva');
  snapshot.ptys = [];
  panel.render();
  expect(panel.stateEl.textContent).toBe('encerrado');
  expect(actions.render).toHaveBeenLastCalledWith(null);
  snapshot.ptys = [info];
  panel.seen = false;
  panel.ctx.agent = () => undefined;
  panel.render();
  expect(panel.roomEl.textContent).toBe('project');
});
