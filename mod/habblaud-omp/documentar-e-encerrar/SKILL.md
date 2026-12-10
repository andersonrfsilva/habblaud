---
name: documentar-e-encerrar
description: Fecha a sessão: documenta, commita, publica release quando cabe, faz push, limpa o que a sessão criou e pede o encerramento seguro pelo Habblaud.
---

Regras de git e deploy: `~/Desenvolvimento/AGENTS.md`, seção "Git" (um branch, um checkout, produção só por tag anotada, CI desligado). Siga também o `AGENTS.md` de cada projeto tocado. Faça os passos em ordem, só para o trabalho desta sessão; trabalho alheio no mesmo checkout fica intocado.

1. **Doc.** Leia `skill://agent-docs` se disponível. Registre só decisões, restrições, armadilhas e estado não inferíveis do código cuja ausência causaria erro; no `CHANGELOG.md` do projeto, se ele existir, o que mudou para o usuário. Sem segredos, resumos genéricos ou fatos inventados; não crie arquivo quando nada precisar ser registrado.
2. **Commit.** Commite só as suas linhas (código e docs), com o namespace `commit` do eval; nunca `git add -A`, stash, branch nova ou worktree. Mensagem no padrão do projeto.
3. **Merge.** Não há branch para mesclar: o trabalho já está no único branch. Se algo desta sessão ficou fora dele (worktree, tag `arquivo/*`, outra cópia), traga com cherry-pick e commite; não crie branch.
4. **Push.** `git push` do branch e das tags novas para o `origin`, só se ele for nosso (`andersonrfsilva/*` ou `teuzbr-cloud/*`); nunca para upstream de terceiros. Confira `git remote get-url --push origin` antes.
5. **Deploy.** Se a sessão mudou algo que roda em produção e o projeto tem script de deploy por tag: `~/Desenvolvimento/_geral/release.sh tag <repo>` e o script com essa tag (veja o runbook do projeto), depois confirme saúde (serviço ativo, health check). Não faça deploy quando o `AGENTS.md` do projeto exige autorização que o usuário não deu nesta sessão, quando não houver script por tag ou quando o deploy mexe em host remoto sem pedido explícito: registre como pendente no passo 1 e siga.
6. **Clear.** Apague o que esta sessão criou e não serve mais: arquivos e pastas em `/tmp`, jobs e serviços em segundo plano que ela iniciou. Não pare processos de outros, não apague `dados/` e nunca rode `git clean -x`.
7. **Encerrar.** Chame `habblaud_encerrar` com o nonce recebido e os caminhos dos documentos gravados (lista vazia se nenhum era necessário).

Se um passo falhar ou deixar algo que exige decisão do usuário (teste quebrado, conflito, deploy com erro), declare o bloqueio com o que fez até ali e **não** chame a ferramenta. Nunca encerre por shell, tmux ou outro meio; se a ferramenta não estiver disponível, mantenha a sessão aberta.
