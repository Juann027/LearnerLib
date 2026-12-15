# Resultados da 2.4.0-dev: interação com o terreno, stalking e NPC de exemplo

Ramo `phase/2.4.0-terrain-interaction`, a partir de `phase/2.3.0-advanced-intelligence` (0adfea9). Tudo é opt-in: sem `TerrainAccess` e sem `Tactics.stalk`, o driver segue o caminho da 2.3.0. A API está em [API.md](../API.md#interação-com-o-terreno-e-stalking-240-dev).

## O que foi entregue

| Parte | Onde |
|---|---|
| `TerrainAccess` (quebrar, cavar, colocar; predicado, permissão, drops, velocidade, limite de mudanças; `Guard` global; `BlockSupply` infinito ou contado; limites do servidor) | `api/TerrainAccess.java`, seção `terrain` da configuração |
| Busca A* por blocos com mudanças planejadas (sobreposição das mudanças anteriores na rota), executor com uma mudança por vez, tempo de quebra pela dureza, reservas e revalidação contra o mundo | `api/TerrainWork.java`, `Movement.Driver` |
| Tag `chunkobservatory:never_modify` e lista fixa de blocos proibidos; blocos com entidade sempre recusados | `data/chunkobservatory/tags/block/never_modify.json` |
| `Tactics.stalk`: seguir fora da visão, parar e se esconder quando observado, aproximar por trás, buscar na última posição | `api/Tactics.java` |
| Exemplo `AdaptiveExamples.intruder` (zumbi vanilla) | `examples/` |
| Arena de servidor `OBS_TERRAIN` e workflows `Nav suites` e `Compat` | `benchmarks/src/terrain`, `.github/workflows/` |

## Verificações (medido)

- Testes unitários (`TerrainWorkTest`, 13 casos): passam no CI.
- Arena `OBS_TERRAIN` (CI 49631185683, b582286): 12 zumbis em salas fechadas saem todos, 24 mudanças, pior tick com 8 mudanças (limite 8); `mobGriefing` desligado e um `Guard` mantêm as paredes (recusa `GUARD`); cavar 6 blocos até um bolsão; ponte de 3 blocos sobre o vazio; pilar de 3 blocos. O stalking falhou nessa execução: aproximou 3,6 blocos enquanto era observado. Com a correção de 3edf52a (parar no mesmo tick em que é visto e só aceitar cobertura que não aproxima), a arena seguinte (CI 49636917732, 5a075c8) passou nas 6 verificações: enquanto o porco olhava, a distância foi de 9,0 para 8,8 blocos, e depois o zumbi chegou por trás a 1,9 bloco.
- Exemplo `OBS_INTRUDER` (mesma execução): com as configurações do exemplo, um zumbi sai cavando de uma sala de terra. A perseguição a jogadores não é testada porque o servidor de CI não tem jogadores.
- Suítes de navegação (`Nav suites` 49631186027, base 2.3.0 contra b582286, três repetições): `dynamic`, padrão, `stairs`, `terrain`, `slab-safety` e `mobility` chegam nos mesmos percursos; ticks diferem de 1 a 3 em ambos os sentidos só nos percursos com fase de agendamento (`OBSERVATORY_DEFAULT`). `stairs`, `terrain` e `slab-safety` são idênticas. Geometria: 340 percursos idênticos (chegada, correção, ticks, erro, colisões, falhas).
- Compatibilidade (`Compat` 49636918124): as 89 classes públicas da 2.3.0 mantêm todas as assinaturas; regiões gravadas por uma versão são lidas pela outra. Listagem em [API_SIGNATURES_2_4_0.txt](../API_SIGNATURES_2_4_0.txt).

## Custo com o terreno desligado (medido)

`Compare` 49635639035, base `phase/2.3.0-advanced-intelligence` contra b582286, 4 rodadas pareadas, porcos em arena com paredes. Mediana das razões candidata/base por rodada:

| Agentes | wander: tick | wander: IA | converge: tick | converge: IA |
|---|---|---|---|---|
| 25 | 0,82 | 0,86 | 1,09 | 1,06 |
| 100 | 0,94 | 1,00 | 1,12 | 1,10 |
| 250 | 1,00 | 1,03 | 0,96 | 0,94 |
| 500 | 1,04 | 1,13 | 1,01 | 1,01 |
| 1000 | 0,98 | 1,00 | 1,04 | 1,07 |

Buscas, chegadas e agentes presos são iguais dentro de 2%. Dentro de um mesmo par a IA varia até ±20% entre rodadas, e as razões mudam de sinal entre cargas e modos; leio como ruído. Com o terreno desligado o driver só faz uma comparação com nulo por passo e uma por falha final de busca.

## Escala (medido, uma vez)

`Scale` 49635758884 (b582286, 8.192 porcos, uma repetição): IA 1,62 ms por tick, MSPT 70 ms contra 49 ms sem LearnerLib, 2.671 objetivos, sem fome de agendamento. Os números ficam na faixa da 2.2.0 (IA 1,2–1,4 ms, MSPT 62–69 contra 39–46 em outro runner). 16.384 não foi rodado: não terminou no limite do runner na 2.2.0.

## Limitações

- Só corpos de uma coluna (largura até 1 bloco, altura até 3).
- A busca com mudanças só começa quando a busca no chão falha; não troca um desvio longo por um atalho cavando.
- Rotas com mudanças não são compartilhadas em squad, e o `RegionMap` não é invalidado pelas mudanças do próprio mob (expira pelo prazo).
- Sem revezamento de stalking em squad.
- Recusas aparecem em `terrainRefusal()`, sem novos valores em `Movement.Failure`.
