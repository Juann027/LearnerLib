# Ensaio de perseguição da versão 2.1

Servidor dedicado de desenvolvimento com NeoForge 21.1.267, Java 21 e dois clientes de protocolo conectados por loopback. O cenário usa uma arena plana com uma barreira, alvos reposicionados pelo servidor e porcos com objetivos vanilla removidos. A configuração solicita 60 TPS. Em cada cenário foram usados 120 ticks de aquecimento e 200 amostras. Os pares comparam a mesma população, com a biblioteca instalada nos dois casos.

| Mobs | MSPT médio sem perseguição | MSPT médio com perseguição | p99 do tick com perseguição | IA média | p99 da IA | Ticks com fila pendente |
|---:|---:|---:|---:|---:|---:|---:|
| 10 | 0,938 | 1,306 | 5,763 | 0,123 | 0,702 | 0 |
| 50 | 0,754 | 1,326 | 4,427 | 0,158 | 1,363 | 0 |
| 100 | 1,080 | 1,716 | 4,046 | 0,224 | 1,185 | 1 |
| 250 | 2,713 | 5,407 | 29,477 | 0,610 | 2,062 | 9 |
| 500 | 6,011 | 8,503 | 13,864 | 1,040 | 3,151 | 31 |
| 1000 | 13,748 | 19,434 | 35,310 | 2,037 | 2,952 | 132 |

Com 500 mobs o custo da IA ficou em 1,040 ms/tick em média. Com 1.000 ficou em 2,037 ms/tick, com p99 de 2,952 ms e 132 ticks com tarefas pendentes entre a primeira e a última amostra. O limite de 2 ms é cooperativo e um callback pode ultrapassá-lo. O custo de tick inclui a movimentação física dos mobs e outras operações do servidor. A taxa configurada e o p99 do MSPT são grandezas diferentes.

Em 1.000 mobs, foram registrados 15.569 avistamentos, 24.558 callbacks com movimento em curso e 104 callbacks em estado de chegada ao destino. São contagens de callbacks, e uma entidade pode contribuir várias vezes. O ensaio cobre somente uma arena e duas conexões automatizadas. A pressão de GC, o CPU do worker, clientes convencionais e mapas de produção exigem medições adicionais.

O [CSV](CHASE_RESULTS.csv) contém média, mediana, p95 e p99, além dos contadores. O [plano de benchmark](BENCHMARK_PLAN.md) descreve como reproduzir o cenário.
