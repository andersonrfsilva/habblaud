// Setup do vitest: muitos testes usam só tempDir().dir; sem isto cada rodada deixava centenas de pastas em /tmp.
import { afterAll } from 'vitest';
import { cleanupTempDirs } from './fixtures';

afterAll(cleanupTempDirs);
