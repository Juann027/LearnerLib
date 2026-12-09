# Medições iniciais do agendador

Execução no ambiente Cloud com Java 21 Temurin, NeoForge 21.1.267, mundo plano e servidor de desenvolvimento a 100 ticks/s como taxa configurada. Cada condição passou por 100 ticks de aquecimento e 200 de captura. A população é de porcos estacionários com a IA vanilla desativada. O cenário gerenciado usa o agendador com cadência distante de 24 ticks e uma ação ociosa. Visão, som, rotas e jogadores ficaram fora desta rodada.

A coluna MSPT mede o intervalo entre os eventos de tick. A coluna IA mede apenas o agendador. Os valores em cada coluna seguem a ordem média, mediana, p95 e p99, em milissegundos.

| Entidades | Agendamento | MSPT | IA (ms/tick) | Callbacks | Ticks com fila pendente |
|---:|---|---:|---:|---:|---:|
| 10 | Inativo | 1.1830 / 0.8436 / 2.5324 / 4.9710 | 0.0000 / 0.0000 / 0.0000 / 0.0000 | 0 | 0 |
| 10 | Ativo | 0.2316 / 0.1353 / 0.8574 / 1.2849 | 0.0073 / 0.0000 / 0.0573 / 0.1037 | 80 | 0 |
| 50 | Inativo | 0.1341 / 0.1083 / 0.1925 / 0.3363 | 0.0000 / 0.0000 / 0.0000 / 0.0000 | 0 | 0 |
| 50 | Ativo | 0.2242 / 0.1152 / 0.3322 / 0.5645 | 0.0072 / 0.0000 / 0.0287 / 0.0796 | 400 | 0 |
| 100 | Inativo | 0.1334 / 0.1078 / 0.1726 / 0.2607 | 0.0000 / 0.0000 / 0.0000 / 0.0000 | 0 | 0 |
| 100 | Ativo | 0.6311 / 0.3994 / 1.3891 / 2.5804 | 0.0138 / 0.0000 / 0.0798 / 0.2372 | 800 | 0 |
| 250 | Inativo | 0.1712 / 0.1279 / 0.2933 / 1.0845 | 0.0000 / 0.0000 / 0.0000 / 0.0000 | 0 | 0 |
| 250 | Ativo | 0.1410 / 0.1285 / 0.2284 / 0.2855 | 0.0154 / 0.0000 / 0.0889 / 0.1354 | 2000 | 0 |
| 500 | Inativo | 0.1774 / 0.1366 / 0.2477 / 0.3669 | 0.0000 / 0.0000 / 0.0000 / 0.0000 | 0 | 0 |
| 500 | Ativo | 0.2154 / 0.1954 / 0.3622 / 0.4895 | 0.0175 / 0.0000 / 0.1069 / 0.1343 | 4000 | 0 |
| 1000 | Inativo | 0.2737 / 0.2135 / 0.4151 / 0.5637 | 0.0000 / 0.0000 / 0.0000 / 0.0000 | 0 | 0 |
| 1000 | Ativo | 0.3305 / 0.2590 / 0.6262 / 0.8028 | 0.0348 / 0.0000 / 0.2192 / 0.2338 | 8024 | 2 |

Em 1.000 agentes ociosos, o agendador mediu 0,0348 ms/tick em média e 0,2338 ms no p99, com trabalho pendente em 2 de 200 ticks. Os callbacks distantes ocorrem em rajadas, por isso vários ticks têm custo zero. A execução única e a ordem fixa expõem diferenças de aquecimento, geração e JIT. Esta medição cobre agendamento ocioso. A carga multiplayer, a taxa de 20 TPS e o orçamento em perseguição exigem as medições descritas no [plano](BENCHMARK_PLAN.md).

Para repetir o ensaio em um mundo descartável, use um servidor de desenvolvimento com um mundo plano vazio e execute `./gradlew -I benchmarks/run.gradle runServer`. O ensaio encerra o servidor após os 12 cenários. Filtre as linhas que começam com `OBS_BENCH`. O código do ensaio fica no [pacote de fontes](../benchmarks/src/main/java/dev/chunkobservatory/benchmark/SchedulerBenchmark.java).
