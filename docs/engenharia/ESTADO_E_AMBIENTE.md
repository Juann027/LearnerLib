# Estado da 2.2.0 e ambiente de trabalho

## Recuperação da 2.2.0 "Adaptive Intelligence"

Até 12/12/2026 às 04:26 UTC o GitHub só tinha `main` (2.1.7). Depois disso o Juan publicou a
branch `phase/2.2.0-adaptive-intelligence`, verificada nesta sessão:

- 12 commits sobre `main` (`ae2e0f1`), o último é `89199db`, como o handoff descreve;
- `docs/HANDOFF_2_2_0.md` presente; `git fsck` sem erros;
- a branch não foi alterada aqui. O trabalho de integração fica em branches próprias:
  `phase/2.2.0-integration` (2.2.0 + CI e harness de benchmark) e
  `phase/2.2.0-navigation-performance` (otimizações portadas da 2.1.7 para a 2.2.0).

## Investigação do HTTP 403

Nesta sessão o push funciona depois de anexar o repositório com permissão de escrita (as branches
`phase/benchmark-infrastructure` e `phase/navigation-performance` foram publicadas). O 403 anterior não
se reproduziu. A causa provável (inferida, não verificada) é que o ambiente anterior tinha só leitura.

## O que roda em cada ambiente

| Etapa | Nesta sessão | GitHub Actions |
|---|---|---|
| Clonar, ler, editar, commitar | sim | sim |
| Compilar o mod (NeoForge, Mojang) | não: `maven.neoforged.net`, `libraries.minecraft.net` e `piston-meta.mojang.com` são bloqueados pelo proxy | sim |
| Testes `trackerTest` | só as classes puras com stubs (ex.: equivalência da busca de rotas) | sim, completos |
| Servidor dedicado, GameTests, benchmarks de servidor | não | sim |
| Microbenchmark da busca de rotas | sim, com stubs | sim |
| Baixar artefatos do Actions | não (armazenamento de blobs bloqueado) | — |

Por isso todos os números de servidor vêm do GitHub Actions e são lidos dos logs dos jobs.

## Diferenças do ambiente de medição

- Runner `ubuntu-latest`: 4 vCPUs AMD EPYC, Temurin 21.0.13. É uma máquina compartilhada de nuvem,
  não um PC de jogador. Números absolutos variam entre runners, por isso as conclusões usam comparação
  pareada no mesmo runner (ver [METODOLOGIA.md](METODOLOGIA.md)).
- Sem jogadores conectados: o servidor roda as entidades só em chunks forçados pelo próprio teste.
- Mundo plano descartável recriado em cada execução, semente 731042.
