# Plano de benchmark

1. Fixe NeoForge 21.1.267, Java 21, versões dos mods, heap, distância de simulação e renderização, CPU, sistema e seed. Copie o mesmo mundo-base antes de cada execução. Congele o horário quando a luz não fizer parte do ensaio.
2. Faça três cenários pareados com o mesmo tipo, quantidade e configuração de mobs. A é NeoForge sem observatório. B usa o observatório instalado sem agentes. C usa os mesmos mobs do cenário B com o programa configurado, sensores e movimento. Para comparar outra biblioteca, adicione um cenário com ações e cadência equivalentes e registre diferenças funcionais.
3. Repita com 10, 50, 100, 250, 500 e 1.000 agentes. Separe perfil ocioso, perseguição em corredor, mundo com obstáculos em alteração e multiplayer com jogadores distribuídos. Para atividade use jogadores reais ou clientes de teste aceitos pelo servidor. FakePlayers são ignorados pelo rastreador.
4. Aqueça cada execução por 120 s, capture 180 s e rode cinco repetições intercaladas. Preserve logs e gravação JFR. Exemplo de início de gravação no host do servidor. Encerrar automaticamente após 180 s.
   
   ```sh
   jcmd "$SERVER_PID" JFR.start name=observatory settings=profile duration=180s filename=/tmp/observatory.jfr
   ```
5. Um mod de teste deve gravar por tick os nanos entre `ServerTickEvent.Pre` e `Post`, e amostrar `Observatory.stats()` imediatamente depois do tick do observatório. Grave também contagem de agentes, callbacks, duração de IA, ticks deferidos, entradas rejeitadas e duração/resultado de solicitação de path. Calcule média, mediana, p95 e p99 em cada execução e reporte cada execução. O CPU do worker e as alocações podem ser extraídos do JFR pelas threads `chunk-observatory-path` e `chunk-observatory-io`; use amostragem de CPU como estimativa e indique o método.
6. Compare heap pós-GC, latência e sucesso de rotas, sinais e passos de comportamento com observações esperadas. Use `/forceload query` e registre eventos de carga de chunk junto ao cenário B. Diferencie tickets forçados de chunks naturalmente carregados por jogadores. Teste bordas descarregadas, cancelamento, restart e corrupção recuperável de uma região.
7. Documente separadamente os objetivos de 20 TPS, cerca de 2 ms/tick adicionais no cenário representativo, fila limitada e degradação sob sobrecarga. O valor configurado em `/chunkobservatory budget` é um prazo cooperativo entre callbacks. Um MSPT medido inclui Minecraft, os outros mods, GC e operações concorrentes.

A [medição inicial do agendador](BENCHMARK_RESULTS.md) cobre a matriz de entidades ociosas. A suíte Gradle cobre determinismo, interrupção, limites de busca, expiração, leitura do formato regional e recuperação lógica. Ela não mede MSPT em carga nem serve para comparar bibliotecas.


## Comparação entre bibliotecas

A meta é liderar em qualidade de decisão e navegação, desempenho sob carga e facilidade de integração. Avalie cada eixo separadamente. Use o mesmo Minecraft e loader, fixe versões e publique dados e cenários de reprodução.

| Eixo | Cenários de referência | Critérios |
|---|---|---|
| IA e percepção | Animal que procura abrigo, NPC em patrulha, companheiro que retoma o seguimento, chefe que interrompe e troca de ação, criatura que investiga uma pista. | Decisões corretas por cenário, tempo para reagir a um evento, retomada de ações e estabilidade quando a evidência muda. Compare com o Brain vanilla, SmartBrainLib e AzureCortex quando houver equivalência. |
| Navegação | Rotas terrestres, aquáticas e aéreas, corpos largos, passagem estreita, destino móvel, obstáculo que muda e borda de chunk descarregado. | Chegadas válidas sobre tentativas, distância e custo da rota, p95 e p99 de latência, tempo de recuperação, colisões e chunks forçados. Compare com o navegador vanilla, PathEngine, Travelers Lib e as opções disponíveis em AzureCortex. Use MineColonies como referência de projeto para rotas de NPC. |
| Custo e escalabilidade | As mesmas tarefas e a mesma distribuição de jogadores com 10 a 1.000 mobs. | p95 e p99 de MSPT, tempo de CPU do servidor e workers, alocação, heap retido, tarefas adiadas e percentual de ações efetivamente concluídas. |
| API e interoperabilidade | Integrar o mesmo mob existente com um sensor, uma ação interrompível e um perfil de movimento. | Alterações necessárias no mob, quantidade de configurações obrigatórias, execução em servidor dedicado, convivência com IA vanilla e capacidade de substituir cada componente. |

Compare implementações com alcance, cadência dos sensores, regras de travessia e qualidade de resultado equivalentes. Registre limitações de compatibilidade e recursos ausentes em cada versão. Uma execução que economiza CPU às custas de menos decisões ou chegadas deve mostrar esse custo na mesma tabela. Para declarar liderança, publique os resultados por eixo com os compromissos observados. O ensaio de arena da 2.1 mede custo e escala dentro do Chunk Observatory.

## Ensaio comparativo de navegação terrestre

Use um mundo plano descartável e execute `./gradlew -I benchmarks/navigation.gradle runServer`. O init script carrega AzureCortex 0.1.7 somente no ambiente de teste. A arena mantém dois chunks ativos para evitar que a ausência de jogadores suspenda a simulação. Todos os navegadores recebem o mesmo spawn, destino e multiplicador de velocidade. São três repetições em ordem rotacionada, com limite de 360 ticks por tentativa. O servidor encerra ao terminar.

Filtre as linhas `OBS_NAV` para obter o CSV. A chegada precisa é medida a menos de 0,633 bloco do centro do destino. A aproximação é medida até dois blocos. Os dados registram as duas para expor diferenças de tolerância. Os detalhes estão no [relatório comparativo](NAVIGATION_RESULTS.md).

## Ensaio de perseguição da versão 2.1

Use um mundo plano descartável e um servidor dedicado de desenvolvimento. Para clientes automatizados locais, configure `server-ip=127.0.0.1`, `server-port=25578` e `online-mode=false` em `run/server.properties`. Execute `./gradlew -I benchmarks/chase.gradle runServer`. O servidor aguarda os jogadores `ObservatoryOne` e `ObservatoryTwo`. O teste constrói uma arena antes da coleta, cria porcos por cenário e alterna a posição dos dois alvos. Grave as linhas `OBS_CHASE`. O servidor encerra ao concluir.

Para reproduzir os clientes de protocolo, instale `minecraft-protocol@1.68.0` em um diretório temporário e execute `NODE_PATH=/caminho/para/node_modules node benchmarks/chase-clients.cjs 25578` na máquina do servidor. A configuração offline se aplica ao teste local. A comparação do ensaio é entre a mesma população com a biblioteca instalada, com e sem o agendamento de perseguição. Os resultados estão em [CHASE_RESULTS.md](CHASE_RESULTS.md).

## Ensaios da versão 2.1.2

Execute os ensaios em sequência, em mundos planos descartáveis. A navegação terrestre agora inclui a configuração padrão e o perfil de intervalo 1. O adaptador vanilla pode pedir a primeira rota em cada tick até iniciá-la. Os mobs terrestres partem apoiados no piso. Use os CSVs rotulados 2.1.2 ao comparar esses adaptadores.

- `./gradlew -I benchmarks/navigation.gradle runServer` executa 60 percursos terrestres.
- `OBS_NAV_SUITE=mobility ./gradlew -I benchmarks/navigation.gradle runServer` executa 12 percursos com bacalhau e abelha, três por espécie e navegador. Use um mundo plano separado para a piscina e a pista aérea.
- `./gradlew -I benchmarks/chase.gradle runServer` executa a perseguição com os dois clientes de protocolo descritos acima. Antes da carga, o servidor verifica oclusão e despertar interno e externo. A métrica de intervalo entre decisões usa ticks entre chamadas consecutivas ao programa. O contador de agentes inclui o aquecimento.
- `./gradlew -I benchmarks/run.gradle runServer` verifica se três agentes que pedem despertar continuam sendo atendidos quando há uma vaga por tick e depois executa o ensaio de agendamento.
- `./gradlew -I benchmarks/decision.gradle runServer` mede decisões pontuais com SmartBrainLib 1.16.11 e Chunk Observatory, em um servidor dedicado. Após oito rodadas de aquecimento há 12 rodadas medidas com ordem alternada. Cada biblioteca despacha as mesmas 65.536 entradas por rodada. Cada resposta é conferida com a prioridade esperada entre perigo, seguir, investigar e patrulhar. A saída usa o prefixo `OBS_DECISION`. A dependência do SmartBrainLib é exclusiva do ensaio. [Versão usada](https://modrinth.com/mod/smartbrainlib/version/O5EpeqI3).

Com Python 3 e um JDK 21 no PATH, execute `python benchmarks/compat.py anterior.jar atual.jar` para comparar assinaturas públicas e verificar a leitura e a gravação do mesmo arquivo de região pelas duas versões.

## Etapa de reação sob carga da 2.1.3

Em um servidor dedicado local com mundo plano descartável, use `OBS_CHASE_SUITE=reaction ./gradlew -I benchmarks/chase.gradle runServer` e conecte os dois clientes de protocolo do ensaio de perseguição. São 1.000 agentes, 120 ticks de aquecimento e 200 de medição por condição. Use a mesma versão do arquivo ChaseBenchmark nas duas bibliotecas, uma pasta de mundo por execução, a semente 731042 e a mesma JVM, porta e configuração de servidor. Os UUIDs dos mobs são fixos neste modo. O custo de iniciar o servidor e conectar os clientes fica fora da janela.

A cada 32 ticks, seis lotes de 32 agentes recebem um evento de perigo direcionado e um pedido de despertar. O programa reconhece o evento e manda interromper o movimento. `OBS_REACTION` conta pedidos emitidos, tratados e pendentes. O intervalo começa no evento Pre e termina no callback que emite a parada. Zero significa que ambos ocorreram no mesmo tick. Uma parada física observada pelo cliente e uma reação a som propagado no mundo exigem ensaios separados.

Use `OBS_CHASE_SUITE=reaction-distance` para obter também `OBS_DISTANCE`. Os intervalos são classificados pela distância entre os olhos do agente e do jogador vivo mais próximo **na decisão anterior**. A instrumentação adicional fica fora das repetições usadas para comparar custo. Sem a variável de ambiente, o ensaio histórico executa todas as populações, sem alertas direcionados.

No ensaio de navegação, `wall_to_lateral_ticks` mede os ticks desde a inserção da parede até um deslocamento lateral de 0,25 bloco em relação à posição no instante da inserção. O valor −1 indica ausência da medição. Esse intervalo inclui a simulação física após o comando de mudança de direção.

O modo `OBS_CHASE_SUITE=responsive` repete o mesmo ensaio direcionado com intervalos de 4/10 ticks e o mesmo orçamento global. Em todos os ensaios de perseguição a persistência da memória fica desligada. O perfil padrão de produção e o perfil RESPONSIVE de produção a mantêm ligada.

Use `OBS_CHASE_SUITE=responsive-standard` para repetir a arena histórica completa, sem alertas, com o intervalo distante de 10 ticks. As opções responsivas são explícitas. A execução padrão continua usando 24 ticks à distância.

## Parede colocada durante a rota

Em um mundo plano descartável, use `OBS_NAV_SUITE=dynamic ./gradlew -I benchmarks/navigation.gradle runServer`. A arena coloca a parede no tick 12 em `NEW_WALL` e no tick 28 em `LATE_WALL`. Cada combinação de cenário e navegador tem três repetições. A biblioteca usa o perfil padrão. O ensaio registra tempo total, ticks com colisão horizontal e ticks entre a inserção da parede e o primeiro deslocamento lateral de pelo menos 0,25 bloco. As rolagens de UUID do mob podem variar a fase inicial do agendador. Compare as medianas e consulte as três observações no CSV.

## Companheiro com interrupção e retomada

Em mundo plano descartável, execute `./gradlew -I benchmarks/companion.gradle runServer` no NeoForge 21.1.267. O script carrega SmartBrainLib 1.16.11 e AzureCortex 0.1.7 apenas nesse ensaio. O servidor dedicado cria um porco por vez e alterna a ordem das bibliotecas a cada rodada. Há uma rodada de aquecimento e seis medidas por biblioteca. O relatório inclui duas execuções independentes em JVMs distintas. Colete as linhas `OBS_COMP`.

O roteiro fornece às três bibliotecas a mesma pista de posição, a mesma janela de risco e a mesma validade da pista. O roteiro usa o mesmo navegador vanilla e a mesma tolerância física de 0,75 bloco para as três implementações. São 345 ticks por rodada, com taxa de servidor configurada em 100 TPS. Os eventos esperados são seguir, perder contato e investigar, interromper por perigo, retomar a investigação, aguardar após a expiração e voltar a seguir quando o jogador reaparece. O CSV registra atraso em ticks de cada transição, interrupção, chegadas físicas durante as respectivas fases e tempo de execução do adaptador de decisão.

Para repetir a arena terrestre com o orçamento de fábrica do AzureCortex, use `OBS_NAV_SUITE=azure-default ./gradlew -I benchmarks/navigation.gradle runServer`, com um diretório de jogo novo. A linha `OBS_NAV_CONFIG` mostra a configuração carregada. A ação recebe os mesmos parâmetros de destino, velocidade, tolerância e limite da comparação anterior. Os demais modos existentes preservam o orçamento experimental de quatro expansões para reprodução dos CSVs antigos.

## Companheiros sob carga com percepção no mundo

Execute `OBS_COMP_SUITE=live ./gradlew -I benchmarks/companion.gradle runServer` num mundo plano descartável. O servidor usa lotes de 100 e 500 companheiros, com uma rodada de aquecimento e três rodadas medidas por biblioteca em cada população. Colete as linhas `OBS_LIVE`. A ordem das bibliotecas é rotacionada em cada rodada.

O alvo é um porco sem IA. No tick 24 ele muda de posição e uma parede passa a bloquear a visão. Um bloco de magma fora da rota representa o perigo entre os ticks 57 e 139. No tick 245, o alvo volta a uma posição visível. Cada mob consulta a linha de visão vanilla, a distância até o perigo e o bloco real no mundo a cada quatro ticks. Os agentes são escalonados em quatro grupos para distribuir o trabalho. As três bibliotecas usam as mesmas regras de retenção da última pista, as mesmas condições de comportamento e o mesmo navegador vanilla. As colisões entre companheiros são desativadas pela equipe da arena.

Uma rodada completa exige as seis transições, a interrupção da investigação e a chegada aos três destinos físicos nas janelas de retirada, investigação retomada e seguimento final. Um p95 de latência igual a −1 indica que mais de 5% dos agentes deixaram de atingir a transição naquela janela. O p95 de trabalho mede percepção, decisão e emissão de rotas pelo adaptador. O p95 do tick total inclui a simulação do mundo. Os dois são tempos de parede medidos no servidor.

## Ensaios da 2.2.0

Todos os ensaios de servidor dedicado podem ser executados com `benchmarks/run-suite.sh <projeto> <script de init> <saída> [VAR=valor ...]`. O script cria um mundo plano novo (semente 215012, `view-distance` 6), roda o servidor até ele encerrar sozinho, guarda o log completo em `<saída>.log` e as linhas `OBS_*` em `<saída>`. Variáveis do próprio script:

| Variável | Efeito |
|---|---|
| `SERVER_PORT` | Porta do servidor (padrão 25578). Permite rodar uma segunda árvore ao mesmo tempo. |
| `KEEP_WORLD=1` | Reaproveita `run/world` (fase de reinício da validação). |
| `CHASE_CLIENTS=1` | Conecta os dois clientes de protocolo (`benchmarks/chase-clients.cjs`, `minecraft-protocol` 1.68.0 em `NODE_PATH`). |
| `GRADLE_ARGS` | Argumentos extras do Gradle. |

Para comparar com a 2.1.7, crie uma worktree do commit `ae2e0f1` e passe-a como `<projeto>`, usando o `run-suite.sh` da árvore nova. Os harnesses de perseguição, agendamento e navegação são idênticos nas duas árvores.

### Geometria (`benchmarks/geometry.gradle`)

Percursos: escadas retas, escadas em canto, níveis mistos de escada e laje, superfícies parciais (neve, tapete, alçapão inferior), terreno irregular, quedas de três e cinco blocos, porta aberta, portão aberto e fechado, porta fechada com e sem permissão, alçapões baixos, zigue-zague de cercas e vãos de uma e duas colunas. Cada percurso roda nas quatro direções horizontais com corpos representativos (galinha 0,4; porco 0,9; zumbi 0,6 × 1,95; aranha 1,4 × 0,9; devastador 1,95 × 2,2) nos navegadores vanilla e Observatory. O zumbi também roda como `ZOMBIE_OPENER`, com permissão de abrir portas. Cada linha `OBS_GEOMETRY` traz percurso, corpo, direção, navegador, resultado esperado pela física, chegada, acerto da expectativa (uma recusa correta conta como acerto), ticks, primeiro tick em movimento, distância percorrida, desvio final, ticks de colisão horizontal, buscas, reparos, falhas, última falha e custo do adaptador em ms. A expectativa de cada combinação está em `GeometryBenchmark.Course.traversable`, com o motivo físico comentado. `OBS_GEOMETRY_REPEATS` define as repetições por combinação.

### Validação (`benchmarks/validation.gradle`)

Verificações de servidor dedicado, cada uma com uma linha `OBS_VALIDATION <nome>,<PASS|FAIL>,<detalhe>`: propriedade de threads, saturação da fila de rotas, justiça e sobrecarga do agendador, remoção de entidade, isolamento de chunks não carregados, cancelamento de rota, persistência de memória e adaptação, leitura do formato da 2.1.7 e gravação antes do reinício. A fase `OBS_VALIDATION_PHASE=restart` com `KEEP_WORLD=1` reabre o mesmo mundo e verifica a memória após o reinício.

### Demonstração (`benchmarks/demo.gradle`)

Cinco cenários com entidades vanilla: companheiro, investigador, territorial, hostil tático e grupo cooperativo. Cada marco atingido gera uma linha `OBS_DEMO`, e cada cenário termina com uma linha de resumo. `OBS_DEMO_SCENARIO` escolhe um cenário. `OBS_DEMO_TRACE=1` imprime rastros de posição e diagnóstico. Nenhum cenário teletransporta mobs nem fornece posições que o agente não percebeu.

### Exemplos (`examples/run.gradle`)

`benchmarks/run-suite.sh . examples/run.gradle <saída>` executa a arena dos exemplos 2.1.x (`OBS_EXAMPLES`, `OBS_VISION`) e a dos exemplos 2.2.0 (`OBS_ADAPTIVE_EXAMPLES`).

### Desempenho pareado

Os ensaios de agendamento (`benchmarks/run.gradle`) e de perseguição (`benchmarks/chase.gradle`, com `CHASE_CLIENTS=1`) foram repetidos em ordem ABBA (base, candidato, candidato, base, base, candidato), com a máquina sem outra carga, e uma execução extra de cada lado com JFR (`-XX:StartFlightRecording=settings=profile`) fora das estatísticas. Os dados brutos ficam em `benchmarks/results/2.2.0/perf/`.
