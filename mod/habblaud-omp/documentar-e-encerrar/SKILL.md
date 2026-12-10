---
name: documentar-e-encerrar
description: Fecha a sessão: documenta, commita, publica release quando cabe, faz push, limpa o que a sessão criou e pede o encerramento seguro pelo Habblaud.
---

Regras de git e deploy: `~/Desenvolvimento/AGENTS.md`, seção "Git" (um branch, um checkout, produção só por tag anotada, CI desligado). Siga também o `AGENTS.md` de cada projeto tocado. Faça os passos em ordem, só para o trabalho desta sessão; trabalho alheio no mesmo checkout fica intocado.

1. **Doc.** Leia `skill://agent-docs` se disponível. Registre só decisões, restrições, armadilhas e estado não inferíveis do código cuja ausência causaria erro; no `CHANGELOG.md` do projeto, se ele existir, o que mudou para o usuário. Sem segredos, resumos genéricos ou fatos inventados; não crie arquivo quando nada precisar ser registrado.
2. **Commit.** Commite só as suas linhas (código e docs), com o namespace `commit` do eval; nunca `git add -A`, stash, branch nova ou worktree. Mensagem no padrão do projeto.
3. **Merge.** Não há branch para mesclar: o trabalho já está no único branch. Se algo desta sessão ficou fora dele (worktree, tag `arquivo/*`, outra cópia), traga com cherry-pick e commite; não crie branch.
4. **Release.** Se a sessão mudou algo que roda em produção e o projeto tem script de deploy por tag, crie a tag anotada no versionamento do projeto (semver quando o projeto usa; senão `~/Desenvolvimento/_geral/release.sh tag <repo>`, que dá `vYYYY.MM.DD[.N]`). Sem mudança de produção, sem tag.
5. **Push.** Só se o `origin` for nosso (`andersonrfsilva/*` ou `teuzbr-cloud/*`; confira `git remote get-url --push origin`), nunca para upstream de terceiros: `git push origin <branch>` e, se houve release, `git push origin refs/tags/<tag>`, só essa tag. Nunca `--tags` nem `--mirror`: levariam as tags `arquivo/*`.
6. **Deploy.** Promova a tag do passo 4 com o script do projeto (veja o runbook) e confirme saúde (serviço ativo, health check). Não promova quando o `AGENTS.md` do projeto exige autorização que o usuário não deu nesta sessão ou quando o deploy mexe em host remoto sem pedido explícito: a tag fica criada, e o deploy pendente (tag e comando) vai para o handoff/doc do projeto num commit próprio, com push como no passo 5.
7. **Clear.** Apague o que esta sessão criou e não serve mais: arquivos e pastas em `/tmp`, jobs e serviços em segundo plano que ela iniciou. Não pare processos de outros, não apague `dados/` e nunca rode `git clean -x`.
8. **Encerrar.** Chame `habblaud_encerrar` com o nonce recebido e os caminhos dos documentos gravados (lista vazia se nenhum era necessário).

Se um passo falhar ou deixar algo que exige decisão do usuário (teste quebrado, conflito, deploy com erro), declare o bloqueio com o que fez até ali e **não** chame a ferramenta. Nunca encerre por shell, tmux ou outro meio; se a ferramenta não estiver disponível, mantenha a sessão aberta.
