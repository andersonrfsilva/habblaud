---
name: documentar-e-encerrar
description: Documenta fatos duráveis da sessão e pede o encerramento seguro pelo Habblaud.
---

Leia `skill://agent-docs` se disponível. Mesmo sem ela, registre apenas decisões, restrições, armadilhas e estado não inferíveis do código cuja ausência causaria erro. Não inclua segredos, resumos genéricos ou fatos inventados. Atualize documentos existentes apropriados e preserve alterações alheias; não invente arquivos quando nada precisar ser registrado.

Ao concluir, chame `habblaud_encerrar` com o nonce recebido e os caminhos dos arquivos gravados (lista vazia se nenhum era necessário). Se houver bloqueio que impeça a documentação, declare-o e não chame a ferramenta. Nunca encerre por shell, tmux ou outro meio; se a ferramenta não estiver disponível, mantenha a sessão aberta.
