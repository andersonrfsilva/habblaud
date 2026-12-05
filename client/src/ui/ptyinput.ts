// Fila de teclas de UM pty: junta o que é digitado enquanto um POST está em andamento e envia em ordem.
// PtyPane mantém uma fila por pty, inclusive quando a tela troca de aba.
// Puro (sem DOM nem xterm): testado em ptyinput.test.ts.

export type PostInput = (id: string, data: string) => Promise<unknown>;
export const INPUT_CHUNK = 16 * 1024;


export class PtyInput {
  private pending = '';
  private sending: Promise<void> = Promise.resolve();

  constructor(
    readonly id: string,
    private post: PostInput,
    private onError: (err: Error) => void = () => undefined,
  ) {}

  /** Enfileira teclas; os envios saem um por vez, na ordem, e só com o texto deste pty. */
  push(data: string): void {
    if (!data) return;
    this.pending += data;
    this.sending = this.sending.then(async () => {
      if (!this.pending) return;
      const data = this.pending;
      this.pending = '';
      try {
        for (let i = 0; i < data.length;) {
          let end = Math.min(i + INPUT_CHUNK, data.length);
          const c = data.charCodeAt(end - 1);
          if (end < data.length && c >= 0xd800 && c <= 0xdbff) end--;
          await this.post(this.id, data.slice(i, end));
          i = end;
        }
      } catch (err) {
        this.onError(err instanceof Error ? err : new Error(String(err)));
      }
    });
  }
}
