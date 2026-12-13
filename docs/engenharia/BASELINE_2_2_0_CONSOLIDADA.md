# Baseline consolidada da 2.2.0 (PRs 2 e 3 integrados)

Ramo `phase/2.2.0-adaptive-intelligence` no commit `58ce5e4` (merge do PR 3, depois do merge do PR 2
em `5d14f21`). Tudo **medido** no GitHub Actions (4 vCPU, Temurin 21.0.13). Os números de execuções
diferentes não devem ser comparados entre si; dentro de cada tabela a comparação é pareada ou da
mesma execução.

Execuções de origem: CI `49000500842` (testes, arena, suíte de steering, benchmark do agendador e
perfil JFR), Compare `49000507969` (4 rodadas ABBA contra a 2.2.0 original, `phase/2.2.0-integration`,
ambos com o mesmo harness) e Scale `49000510444` (2 repetições).

## 1. Contra a 2.2.0 original (`89199db` + harness), pareado

Mediana das rodadas e intervalo das diferenças entre rodadas (mínimo..máximo).

| Agentes | Modo | MSPT | Tempo de IA | Objetivos concluídos |
|---|---|---|---|---|
| 100 | wander | ruído | -13,1% (-14..-11) | ruído |
| 250 | wander | ruído | -10,9% (-12..-5) | ruído |
| 500 | wander | ruído | ruído | +68% (+66..+74) |
| 1000 | wander | ruído | +16,2% (+13..+18) | +239% (+237..+245) |
| 100 | converge | ruído | -11,5% (-16..-4) | ruído |
| 250 | converge | -0,8% (-4..-0) | -8,9% (-13..-3) | ruído |
| 500 | converge | ruído | -12,2% (-14..-8) | +60% (+59..+64) |
| 1000 | converge | -3,4% (ruído) | ruído | +173% (+167..+176) |

Com 1000 agentes no wander o tempo de IA sobe 16% porque a 2.2.0 consolidada conclui 3,4 vezes mais
objetivos; por objetivo concluído o custo cai cerca de 66% (derivado: 1,116 ms / 3850 contra
0,957 ms / 1133). Os ticks contra parede sobem junto com o número de porcos andando (+33% a +114%).

## 2. Escala: 1000, 2000 e 4000 agentes (Scale, mesma execução)

`none` = os mesmos porcos sem LearnerLib (parados). Tick em ms; IA = tempo do runtime por tick.

| Agentes | Modo | Tick médio | p50 | p95 | p99 | IA média | IA p99 | Objetivos | Física dos porcos | GC (ms) | `steerAll` |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 1000 | wander | 11,07 | 10,90 | 11,84 | 18,13 | 1,20 | 1,64 | 3749 | 8,86 | 39 | 0,12 |
| 1000 | wander sem IA | 7,16 | 6,35 | 10,84 | 18,34 | – | – | – | 5,43 | 46 | – |
| 2000 | wander | 20,49 | 20,14 | 21,75 | 29,86 | 1,38 | 1,70 | 4638 | 17,54 | 72 | 0,24 |
| 2000 | wander sem IA | 11,68 | 11,47 | 13,05 | 19,66 | – | – | – | 10,43 | 54 | – |
| 4000 | wander | 37,79 | 37,30 | 41,58 | 46,40 | 1,68 | 2,00 | 4638 | 33,34 | 129 | 0,42 |
| 4000 | wander sem IA | 23,71 | 23,43 | 25,96 | 31,74 | – | – | – | 21,52 | 58 | – |
| 1000 | converge | 12,63 | 12,22 | 14,64 | 23,06 | 1,32 | 2,21 | 2304 | 10,31 | 73 | 0,14 |
| 2000 | converge | 23,86 | 23,29 | 27,91 | 34,65 | 1,67 | 2,43 | 3086 | 20,48 | 94 | 0,30 |
| 4000 | converge | 44,45 | 43,59 | 52,29 | 56,54 | 1,92 | 2,55 | 2890 | 39,52 | 202 | 0,51 |

Leitura:

- O tempo do LearnerLib cresce pouco com a população (1,2 → 1,7 ms no wander de 1000 para 4000),
  porque o agendador atende no máximo 256 agentes por tick. A maior parte da diferença de tick entre
  "com IA" e "sem IA" é física vanilla dos porcos que passam a andar (33 ms contra 22 ms com 4000).
- Com 4000 agentes os objetivos param de crescer (wander) ou caem (converge 2890 contra 3086 com
  2000): cada agente recebe uma decisão a cada ~16 ticks. É o alvo da fase do agendador.
- 5000 agentes não cabem: `ObservatoryRuntime.MAX_AGENTS` é 4096. Mudar esse limite é decisão do Juan.
- `steerAll` visita todos os agentes; a versão do PR 4 visita só quem tem rumo válido.

## 3. Verificações no servidor

Arena de exemplos: aprovada. Suíte de chunks e steering adiado: 12 de 12 (ver
[RESULTADOS_GRUPOS_E_CHUNKS.md](RESULTADOS_GRUPOS_E_CHUNKS.md), seção 3.2).
