# Validação do LearnerLib 2.2.0-dev

Resultados dos ensaios executados neste ciclo. Todos os dados brutos estão em `benchmarks/results/2.2.0/`. Nenhuma tentativa foi descartada: execuções antigas foram renomeadas com o commit em que rodaram e mantidas.

## Ambiente

| Item | Valor |
|---|---|
| Máquina | Contêiner Linux em nuvem, 4 vCPU, 15 GB de RAM (CPU compartilhada; tempos têm ruído) |
| JVM | OpenJDK 21.0.13, opções padrão do `runServer` do ModDevGradle |
| Minecraft / NeoForge | 1.21.1 / 21.1.267 |
| Mundo | Plano, novo a cada execução, semente 215012, `view-distance` 6 |
| Base de comparação | Worktree de `ae2e0f1` (2.1.7) com os mesmos harnesses |
| Clientes | Clientes de protocolo `minecraft-protocol` 1.68.0 no ensaio de perseguição. Nenhum cliente gráfico foi usado neste ciclo. |

## Build e testes

| Verificação | Resultado |
|---|---|
| `./gradlew build` (inclui `test` e `trackerTest`) | Sucesso. 35 testes JUnit, 0 falhas. As três linhas `OK` do `trackerTest`. |
| JAR candidato | `build/libs/learnerlib-2.2.0-dev.jar` em `29083e3`, sem classes de benchmark ou de exemplo, SHA-256 `9971879b24da12716aa0d174e07f751ab3b4b3b32294554094fb005ffa23e1c5` (o hash depende dos metadados do ZIP do build) |
| Compatibilidade de API | `benchmarks/compat.py` contra o JAR 2.1.7: nenhuma assinatura removida. Ver [COMPATIBILIDADE_2_2_0.txt](COMPATIBILIDADE_2_2_0.txt). |
| Formato regional | Ida e volta entre o leitor/escritor 2.1.7 e o 2.2.0 verificada pelo `compat.py`. |

Os testes JUnit cobrem modelo de terreno (escadas em todas as orientações e cantos, lajes, neve, tapetes, alçapões, portas, cercas, quedas, corpos largos), memória espacial (decaimento, limites, fusão, persistência), adaptação (limites, decaimento, persistência), estimativas de evidência, squads (alcance, limites, reservas, papéis, rotas compartilhadas), primitivas táticas determinísticas, campo de atividade, interpretações do perfil espacial e `Cognition.priority`.

## Regressão de navegação contra a 2.1.7

As seis suítes históricas (`OBS_NAV_SUITE` = `dynamic`, padrão, `stairs`, `terrain`, `slab-safety`, `mobility`) rodaram na base e no candidato em `c5c2bb2` (`candidate/`) e de novo em `e34224d` (`candidate-e34224d/`), depois do memo de revalidação. As execuções intermediárias estão em `candidate-cf1730d/` e `candidate-f2ed5b8/`. A tabela mostra `c5c2bb2`. Em `e34224d` os resultados ficaram iguais ou melhores que a base em todos os percursos, com diferenças de 1 tick em STEP e FLY. Medianas em ticks, três repetições por combinação.

| Percurso | Base 2.1.7 | Candidato | Observação |
|---|---:|---:|---|
| NEW_WALL (dinâmico, padrão) | 108 | 108 | 19 → 18 ticks de colisão |
| LATE_WALL (dinâmico, padrão) | 117 | 111 | 25 → 21 ticks de colisão, reação 6 → 5 ticks |
| WALL | 107 / 110 | 105 / 107 | 21 → 18 ticks de colisão |
| STRAIGHT, STEP, WIDE | 88–99 | 88–98 | iguais ou 1–2 ticks menores |
| Escadas (12 percursos) | 88–96 | 88–96 | 12/12, zero colisão, idênticos |
| Lajes, segurança de laje | idênticos | idênticos | laje molhada continua recusada |
| Porta aberta e fechada (porco 0,9) | 0/3 | 0/3 | recusa correta: a folha aberta não deixa 0,9 bloco num corredor de um bloco. Zero colisão no candidato e 849 ticks no vanilla. |
| FLY / SWIM | 78 / 271 | 79 / 271 | dentro da variação de fase do agendador |

Nenhum percurso piorou de forma relevante. Todas as taxas de chegada são iguais às da base.

## Geometria nova

`candidate/geometry-run3-c5c2bb2.csv`, uma repetição por combinação nas quatro direções. A repetição em `e34224d` (`candidate-e34224d/geometry.csv`) deu o mesmo total de 171/172. "Acerto" significa coincidir com a expectativa física: chegar quando o corpo cabe e recusar quando não cabe. As execuções anteriores (`geometry-run1-cf1730d`: 165/172; `geometry-run2-f2ed5b8`: 169/172) estão preservadas.

| Percurso | Corpos | Observatory acertos | Observatory colisão (ticks) | Vanilla acertos | Vanilla colisão (ticks) |
|---|---|---:|---:|---:|---:|
| STAIRS | chicken, pig, zombie, spider, ravager | 20/20 | 20 | 16/20 | 80 |
| CORNER_STAIRS | pig, zombie, ravager | 12/12 | 0 | 10/12 | 0 |
| MIXED_LEVELS | pig, zombie, ravager | 12/12 | 0 | 10/12 | 0 |
| PARTIAL_SURFACES | pig, zombie, ravager | 12/12 | 4 | 10/12 | 0 |
| UNEVEN | pig, zombie, ravager | 11/12 | 82 | 10/12 | 126 |
| DROP_THREE | pig, zombie | 8/8 | 0 | 8/8 | 0 |
| DROP_FIVE | pig, zombie | 8/8 | 0 | 8/8 | 0 |
| OPEN_DOOR | chicken, pig, zombie | 12/12 | 0 | 12/12 | 1228 |
| CLOSED_DOOR | zombie, zombie_opener | 8/8 | 0 | 4/4 | 0 |
| FENCE_GATE_OPEN | chicken, pig, zombie | 12/12 | 0 | 12/12 | 0 |
| FENCE_GATE_CLOSED | chicken, pig, zombie | 12/12 | 0 | 12/12 | 0 |
| LOW_TRAPDOORS | pig, zombie | 8/8 | 0 | 8/8 | 1256 |
| FENCE_SLALOM | pig, zombie, spider | 12/12 | 0 | 10/12 | 168 |
| TWO_WIDE_GAP | zombie, spider, ravager | 12/12 | 13 | 8/12 | 24 |
| ONE_WIDE_GAP | zombie, spider, ravager | 12/12 | 0 | 10/12 | 144 |
| **Total** | | **171/172** | | **148/168** | |

Leitura cuidadosa:

- **A falha restante do Observatory** é UNEVEN com devastador no sentido oeste. O mob percorreu o trajeto inteiro e o driver declarou chegada, mas parou a 0,696 bloco do centro do destino, acima do limite de 0,632 do harness. Corpos que ocupam um número par de colunas planejam por quinas de bloco, a cerca de 0,707 do centro. No último waypoint o driver só se desloca ao centro exato quando o corpo cabe ali. Neste destino o terreno irregular não permite isso nesse sentido, e o mob parou na quina. É uma limitação de precisão de chegada (ver [LIMITATIONS.md](LIMITATIONS.md)), não falta de rota. A mesma combinação falhou de forma idêntica na nova execução em `e34224d`.
- **Aranhas no vanilla:** nos percursos FENCE_SLALOM e ONE_WIDE_GAP, as aranhas vanilla chegam ao destino escalando. A expectativa física do ensaio é a de um corpo terrestre de 1,4 bloco sem escalada, então essas chegadas contam como erro do vanilla. A escalada é uma capacidade real do vanilla que o LearnerLib não modela, e essas linhas não devem ser lidas como superioridade.
- O vanilla não tem objetivo de abrir portas, por isso não roda com `ZOMBIE_OPENER` (4 tentativas em vez de 8).
- Os 20 ticks de colisão do Observatory em STAIRS e os 13 em TWO_WIDE_GAP são contatos breves com a borda do degrau ou do vão. Nenhum impediu a chegada.

## Validação em servidor dedicado

`validation/main-734e0a1.csv` e `validation/restart-734e0a1.csv` (as execuções anteriores, em `main.csv` e `restart.csv` do commit `9c6a457`, também passaram).

| Verificação | Resultado |
|---|---|
| thread_ownership | 5/5 chamadas de outra thread recusadas |
| queue_saturation | 64 pedidos, 47 rejeitados, 17 concluídos, fila máxima 16, esvaziada em 7 ticks |
| fairness_overload | 600 agentes, orçamento de 0,5 ms e 64 callbacks, decisões de 40 µs, 30 engajados. Nenhum agente sem atendimento (mínimo de 7 decisões). Engajados com média de 30,3 decisões contra 7,4 dos ociosos. Degradação ativa por 422 ticks e desligada 42 ticks após a remoção da carga. Atraso máximo de 58 ticks. |
| entity_removal | agente desanexado, programa parado, squad vazio |
| chunk_isolation | destino em chunk não carregado: `UNLOADED`, nenhum chunk carregado (1690 → 1690), mob parado |
| route_cancellation | parada imediata, deriva de 0,000 bloco após a parada |
| persistence_roundtrip | campos 2.1.7 preservados, listas novas restauradas |
| legacy_2_1_7_format | anexo 2.1.7 restaurado. Agente sem dados novos regrava o layout 2.1.7. |
| restart_save / world_restart | memória encontrada 1 tick após reabrir o mundo |

Resultado: 10/10.

## Demonstrações de jogo

`demo/demo-734e0a1.csv` (e a execução anterior em `demo/demo.csv`). Todos os cenários usam entidades vanilla, percepção real (visão, sons e vibrações emitidos pelo harness como eventos do mundo) e o driver de movimento. Não há teletransporte.

| Cenário | Marcos | Destaques |
|---|---:|---|
| Companheiro | 8/8 | segue o dono e sobe uma plataforma de degraus, perde contato, investiga a última posição, evita um perigo novo (0 contatos), retoma e readquire o dono |
| Investigador | 6/6 | detecta vibração, aproxima-se, busca, recebe um segundo som (1 reinício), abandona com evidência velha |
| Territorial | 6/6 | 3 voltas de patrulha, lembra a rota inválida e não falha de novo em uma volta completa, volta ao abrigo |
| Hostil tático | 7/7 | após 4 investidas fracassadas troca para manter distância (0,67 contra 0,70), recua com vida baixa e retoma |
| Grupo | 5/5 | 3 membros recebem o avistamento, papéis distintos, flancos opostos a 10 blocos, 1 conflito de reserva evitado, 568 entregas limitadas pelo quadro |

Total: 32/32. O compartilhamento de rotas (`RouteShare`) não foi acionado na demonstração (`routesShared=0`) e é coberto apenas por teste unitário.

## Exemplos de integração

`examples/examples.csv`: arena 2.1.x (`OBS_EXAMPLES`, `OBS_VISION`) e arena 2.2.0 (`OBS_ADAPTIVE_EXAMPLES`) passaram.

- A criatura territorial patrulha, investiga um som fora dos cantos da patrulha e volta à toca quando ferida.
- O hostil investiga um som de sujeito não visto.
- O chefe se aproxima de um alvo ouvido e fica engajado.
- O perfil `heavyWalker` (1,8 × 2,6) passa por um vão de duas colunas e recusa um vão de uma coluna com `UNREACHABLE`.

Esse ensaio revelou que o `selector` com memória não deixava a condição de vida baixa interromper a patrulha. Daí `Cognition.priority`.

## Desempenho

### Método

- **Ensaios:** agendamento ocioso (`benchmarks/run.gradle`) e perseguição com dois clientes de protocolo (`benchmarks/chase.gradle`), ambos os harnesses idênticos nas duas árvores.
- **Ordem:** ABBA (base, candidato, candidato, base, base, candidato), três execuções de cada lado, uma JVM e um mundo novo por execução, sem outra carga na máquina.
- **Agregação:** a tabela mostra a média das médias por execução e o intervalo entre execuções. O tempo de IA é o tempo do `runTick` do observatório (callbacks de decisão e de movimento), e o tempo de tick é o tick inteiro do servidor.
- **Taxas de tick:** o agendamento roda com a taxa padrão. A perseguição usa 60 TPS (configuração histórica do harness), com 120 ticks de aquecimento e 200 de medição por população.
- **Hardware:** esta máquina é cerca de 2 vezes mais lenta que a dos relatórios históricos (1.000 agentes ociosos: 0,064 ms aqui contra 0,0348 ms no relatório da 2.1). Por isso só os pares medidos aqui são comparados.
- **Dados brutos:** `benchmarks/results/2.2.0/perf/`. Os scripts usados (`perf.sh`, `perfsum.py`, `jfrsum.py`, `fast.jfc`) estão na mesma pasta.

### Agendamento ocioso (candidato `734e0a1`)

| Agentes | IA base (ms/tick) | IA candidato | Δ | Tick base (ms) | Tick candidato |
|---:|---:|---:|---:|---:|---:|
| 10 | 0,0157 | 0,0152 | −3% | 0,44 | 0,41 |
| 100 | 0,0171 | 0,0158 | −8% | 0,38 | 0,33 |
| 250 | 0,0341 | 0,0331 | −3% | 0,43 | 0,38 |
| 500 | 0,0385 | 0,0400 | +4% | 0,60 | 0,51 |
| 1.000 | 0,0637 | 0,0621 | −3% | 0,83 | 0,81 |

Os callbacks são os mesmos nas duas versões (8.000 a 8.015 por janela em 1.000 agentes) e as faixas entre execuções se sobrepõem. Sem regressão.

### Perseguição

Primeiro par (`perf/*-chase-[1-3].csv`, candidato `734e0a1`), médias de três execuções:

| Agentes | IA base | IA candidato | Δ IA | Callbacks base → candidato | Ticks com fila | p99 do intervalo entre decisões (ticks) | Tick médio base → candidato |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 10 | 0,204 | 0,221 | +9% | 786 → 921 | 0 → 0 | 4 → 4 | 2,71 → 2,78 |
| 100 | 0,389 | 0,495 | +27% | 14.152 → 13.845 | 0,3 → 0 | 4 → 4 | 4,01 → 4,65 |
| 250 | 1,092 | 1,349 | +24% | 40.342 → 39.907 | 5 → 18 | 4,3 → 5,0 | 9,65 → 9,53 |
| 500 | 2,009 | 2,048 | +2% | 31.980 → 22.952 | 195 → 199 | 7,7 → 8,3 | 16,29 → 15,42 |
| 1.000 | 2,019 | 2,028 | +0% | 23.756 → 21.064 | 199 → 199 | 29 → 52 | 28,62 → 29,02 |

O aumento de custo passou do limite de investigação de 10%. A investigação seguiu estes passos:

1. **JFR** com amostragem de 10 ms e depois de 1 ms (`perf/*-chase-jfr2.jfr`): poucas amostras dentro do `runTick` (cerca de 200 por execução) e nenhum ponto quente novo.
2. **Instrumentação temporária**, aplicada igualmente às duas árvores e não versionada (`perf/instrumented/`). O custo da decisão (`update`) ficou praticamente igual. O custo de cada passo de movimento subiu de 3,4 para 5,2 µs em 100 agentes, de 3,3 para 5,6 µs em 250 e de 7,9 para 10,8 µs em 1.000. Esse custo vem das avaliações do modelo de terreno por geometria de colisão: 10 a 16 por passo, a maior parte no planejamento, mais as varreduras de volume do corpo. O gancho `getBlockPathType` é marginal.
3. **Memo por passo na revalidação** (`e34224d`): reduziu as avaliações em 10% a 13% por passo, com efeito de tempo dentro do ruído. Foi mantido por ser pequeno e exato. O segundo par (`perf/memo-e34224d/`) mostrou IA +15%, +21%, +12% e +25% em 10, 50, 100 e 250 agentes. As médias da base variaram até 18% entre os dois pares (100 agentes: 0,389 e 0,459), o que dá a ordem de grandeza do ruído.
4. **Intervalo entre decisões com 1.000 agentes:** o p99 subiu de cerca de 29 para cerca de 51 ticks. A causa não é o custo por callback. Com 199 de 200 ticks com fila, a degradação dobrava o intervalo distante (24 para 48 ticks). Como ela não reduziu o MSPT, passou a ser opcional e desligada por padrão (`29083e3`). O terceiro par, abaixo, mede o código final.

Terceiro par, código final (`perf/final-29083e3/`, degradação desligada por padrão):

| Agentes | IA base | IA candidato | Δ IA | Callbacks base → candidato | Ticks com fila | p99 do intervalo entre decisões | Tick médio base → candidato | p99 do tick base → candidato |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 10 | 0,215 | 0,230 | +7% | 832 → 810 | 0,3 → 0,7 | 4 → 4 | 2,69 → 2,53 | 5,38 → 4,96 |
| 50 | 0,382 | 0,359 | −6% | 6.217 → 6.331 | 0,7 → 0,7 | 4 → 4 | 3,47 → 2,94 | 5,32 → 4,68 |
| 100 | 0,472 | 0,494 | +5% | 14.204 → 14.091 | 1,0 → 0,7 | 4 → 4 | 4,50 → 4,15 | 6,40 → 7,34 |
| 250 | 1,118 | 1,214 | +9% | 39.852 → 40.588 | 5 → 10 | 4,3 → 4,3 | 9,81 → 9,05 | 14,88 → 14,13 |
| 500 | 1,980 | 2,034 | +3% | 37.683 → 27.043 | 186 → 199 | 7,0 → 7,7 | 15,45 → 14,93 | 25,20 → 25,13 |
| 1.000 | 2,017 | 2,040 | +1% | 23.860 → 23.722 | 199 → 199 | 28,3 → 28,0 | 28,57 → 26,24 | 42,40 → 43,61 |

Todos os 1.000 agentes receberam decisões nas duas versões. Com a degradação desligada, o intervalo entre decisões com 1.000 agentes voltou ao da base. Em 500 agentes o candidato concluiu 28% menos callbacks (faixas de 19.405 a 33.244 contra 33.092 a 41.133 entre execuções). Isso mostra o custo maior por passo quando o orçamento satura.

Conclusão: o modelo de terreno por geometria custa cerca de 2 µs a mais por passo de movimento no ensaio de perseguição, o que aumentou o tempo de IA entre 5% e 27% nos três pares enquanto o orçamento não satura (a variação entre pares é da mesma ordem que o ruído da base). Com o orçamento saturado (500 e 1.000 agentes), o tempo de IA continua limitado a cerca de 2 ms, o MSPT não piora e cabem até 28% menos callbacks no orçamento (em 500 agentes; em 1.000, igual no par final). É o custo da capacidade nova de terreno: escadas em todas as orientações, colisão real, corpos largos e portas. Ele foi medido e não está escondido. O orçamento cooperativo (`/chunkobservatory budget`) e os intervalos por agente (`Settings`) continuam sendo os controles do operador.

## Concorrentes

Disponibilidade verificada em dezembro de 2026 pela API do Modrinth e pelos scripts existentes:

| Biblioteca | Versão para NeoForge 1.21.1 | Licença | Situação neste ciclo |
|---|---|---|---|
| Vanilla | 1.21.1 | — | Comparado nas suítes de navegação e geometria |
| SmartBrainLib | 1.16.11 | MPL-2.0 | Comparação de decisão e de companheiros da 2.1.4 preservada. Não repetida. |
| AzureCortex | 0.1.7 (CurseForge, via cursemaven) | ver [LICENSE_AUDIT.md](LICENSE_AUDIT.md) | Incluído na suíte de navegação padrão: 0/3 em todos os percursos com o orçamento de quatro expansões, como na base |
| PathEngine | 0.1.4 (dezembro de 2026) | Todos os direitos reservados, sem código-fonte público | Não integrado: API não documentada e licença restritiva |
| Travelers Lib | 1.1 | Todos os direitos reservados | Biblioteca de animais e utilidades, não de navegação. Não comparável. |
| MineColonies | — | GPL-3.0 (fork de pathfinding) | Referência de arquitetura apenas |

Nenhum concorrente é dependência de produção. Nenhuma alegação de superioridade geral é feita: as comparações valem para os percursos e corpos descritos.

## O que não foi verificado

- Cliente gráfico real: nenhum teste neste ciclo.
- Escalada, voo e natação com perfis novos.
- `RouteShare` em mundo.
- Ramos dos exemplos que dependem da visão de jogadores reais.
- Matriz completa de carga (todas as categorias × todas as populações): só agendamento ocioso e perseguição foram medidos, ver a seção de desempenho.
- Alocação, GC e CPU do worker: as gravações JFR foram preservadas, mas não foram analisadas além da distribuição de amostras de CPU da thread do servidor.
- Ensaio sustentado a 20 TPS com aquecimento de 120 s e captura de 180 s (metodologia histórica do plano): não executado. Os ensaios usam as janelas curtas dos harnesses.
