# 189 — Live pausado sem timer e histórico solto ao fechar conversa

P3 · S · risco baixo · perf · 7790ec3f, 2026-12-16.

## Mudança
- `jvmMain/.../DesktopLiveAudio.kt:47`: `while (paused()) delay(20)` acorda 50×/s com a reprodução pausada; trocar
  por espera em sinal (ex.: `StateFlow<Boolean>.first { !it }`) preservando retomada imediata.
- `commonMain/.../data/ReadingController.kt`: `close()` limpa a lista publicada mas mantém o `ConversationState`;
  liberar o histórico da conversa fechada depois da gravação final e preservar âncora/rascunho que a reabertura usa.

## Aceite
Testes JVM do `shared` existentes para Live e leitura verdes, mais um teste de que `close()` solta o histórico.
