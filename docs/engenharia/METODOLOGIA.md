# Metodologia de benchmark

## Onde roda

Tudo que precisa do NeoForge roda no GitHub Actions (`.github/workflows/ci.yml` e `compare.yml`),
porque esta sessão não alcança os repositórios Maven do NeoForge e da Mojang. Cada execução de servidor
usa `ci/run-server.sh`: mundo plano novo (`ci/server.properties`, semente 731042), EULA, timeout, e falha
se a linha marcadora não aparecer. Em falha o script imprime o relatório de crash e a pilha da thread
do servidor.

## Jobs

| Job | O que mede | Entidades |
|---|---|---|
| Build and Gradle tests | compilação, `trackerTest` (inclui equivalência da busca de rotas) e microbenchmark da busca | — |
| Dedicated server arena | exemplos de comportamento (abrigo, companheiro, patrulha, preempção vanilla, visão com oclusão, detach) | 9 |
| Scheduler benchmark | custo do agendador com decisões vazias, gerenciado contra não gerenciado | 0 a 2000 |
| Navigation workload | navegação com obstáculos: `none` (porcos sem metas), `learnerlib` (mesmos porcos com agentes) e `vanilla` (IA vanilla, referência de comportamento diferente) | 0 a 1000 |
| Compare (Paired workload) | base e candidato alternados no mesmo runner | 25 a 1000 |

### Carga de navegação

`benchmarks/src/workload`: arena cercada, densidade constante (cerca de um porco por 16 blocos de piso),
paredes de pedra de 2 blocos a cada 8 blocos em posições fixas pela semente. Modos:

- `wander`: cada agente escolhe metas próprias a até 12 blocos.
- `converge`: grupos de 25 agentes compartilham a mesma meta, que muda a cada 160 ticks. Representa
  bandos e grupos que perseguem o mesmo alvo, onde há trabalho de rota redundante.

Taxa de tick 100 (o servidor não dorme entre ticks), 200 ticks de aquecimento e 400 amostras por fase.
Um porco removido durante a medição derruba o teste, para que nenhuma medição rode com menos
entidades do que declara.

## Métricas por linha `OBS_WORK`

MSPT médio, mediano, p95, p99 e máximo (tempo de parede de `ServerTickEvent.Pre` a `Post`), tempo de IA
do runtime (médio e p99), callbacks, CPU da thread do servidor, bytes alocados por ela, contagem e
tempo de GC, heap usado, metas emitidas, chegadas, bloqueios e contadores de navegação (buscas, fatias,
nós retirados da fronteira, amostras de terreno, acertos de cache, rotas encontradas e falhas).

O benchmark do agendador imprime linhas `OBS_BENCH` com o mesmo tipo de métrica.

## Estatística

- Uma execução de aquecimento descartada, depois 3 execuções medidas; tabelas mostram a mediana entre
  execuções.
- Uma execução extra com JFR (`settings=profile`) gera `hot-methods`, `allocation-by-site`,
  `gc-pauses` e `cpu-load`. Ela não entra nas estatísticas.
- Comparações entre versões usam o workflow `Compare`: as duas versões rodam alternadas (ABBA) no
  mesmo runner com o mesmo harness, e a tabela mostra a mediana da variação por rodada e a menor e a
  maior variação. Runners diferentes não são comparados entre si.
- Microbenchmarks (sem servidor) e resultados de servidor são relatados separadamente.

## Regras

- Mesma semente, mesma arena, mesmas contagens para base e candidato.
- Nenhuma carga é alterada para favorecer uma versão; mudanças de comportamento aparecem nas colunas de
  metas, chegadas e bloqueios.
- Uma otimização sem ganho medido acima do ruído entre rodadas é revertida e registrada.
- Runner de nuvem com 4 vCPUs não representa o PC de um jogador; os números servem para comparar
  versões, não para prometer desempenho em outra máquina.

## Como rodar localmente (máquina com acesso ao NeoForge)

```
./gradlew build                                   # compila e roda trackerTest
./gradlew routeBench                              # microbenchmark da busca de rotas
ci/run-server.sh 900 build/ci/examples.log "OBS_EXAMPLES PASS" -I examples/run.gradle
OBS_WORK_MODE=wander OBS_BENCH_COUNTS=0,100,500 ci/run-server.sh 1500 build/ci/work.log OBS_WORK_DONE -I benchmarks/workload.gradle
python3 benchmarks/tools/summarize_workload.py build/ci/work build/ci/work.log
```
