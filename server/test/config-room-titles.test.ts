import { expect, it } from 'vitest';
import { loadConfig } from '../config';

it('mantém títulos de sala desligados por padrão e aceita ativação explícita', () => {
  const env = { HOME: '/nonexistent', HABBLAUD_IN_DOCKER: '0' };
  expect(loadConfig(env, []).roomTitles).toBe(false);
  expect(loadConfig({ ...env, HABBLAUD_ROOM_TITLES: '1' }, []).roomTitles).toBe(true);
  expect(loadConfig({ ...env, HABBLAUD_ROOM_TITLES: '0' }, []).roomTitles).toBe(false);
});
