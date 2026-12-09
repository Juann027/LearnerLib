# Visão filtrada entre entidades vivas na 2.1.5

Um guarda pode vigiar aldeões e um predador pode procurar presas usando o sensor da biblioteca. O consumidor chama `agent.visionTargets(Sheep.class, target -> target == presa)` depois de anexar o agente com visão habilitada. A observação passa por distância, campo visual, luminosidade e oclusão e alimenta a mesma memória usada para jogadores. O sensor seleciona até um alvo visível em cada decisão. A política padrão procura jogadores.

A consulta customizada restringe o tipo e a caixa de busca. O sensor examina uma janela rotativa de até 16 candidatos por decisão e faz até duas verificações de visibilidade. A consulta do Minecraft ainda monta uma lista local antes dessa janela, portanto o custo de enumerar entidades cresce com a densidade do tipo procurado. Em consultas com muitas entidades do mesmo tipo, interessa medir também quanto tempo um alvo raro espera até sua vez. O predicado pertence ao agente e é reaplicado pelo consumidor ao anexá-lo de novo.

## Ensaios em servidor dedicado

O teste funcional usa um observador, uma presa, um indivíduo neutro e uma parede de pedra. Verificou aquisição, 34 callbacks com a parede fechada, rejeição do neutro e nova aquisição. Os exemplos de seguimento, abrigo, patrulha, preempção e remoção também passaram.

No ensaio de carga, porcos estacionários com Settings.DEFAULT observaram duas ovelhas. Um predicado aceitou uma delas. Uma parede encobriu a presa durante 60 ticks e foi removida ao fim do tick. O primeiro tick seguinte conta como um tick de latência. Os agentes partiram juntos, com empurrões entre membros da equipe desativados. A janela de custo contém 150 ticks por população, em uma JVM, primeiro 100 e depois 500. O p95 do tick cobre os eventos Pre a Post do servidor. A configuração local, o aquecimento e outros trabalhos da JVM afetam esses tempos.

| Agentes | Detectaram após abertura | Detecções indevidas | Latência p95 / p99 | IA p95 | Tick p95 | Ticks com fila |
|---:|---:|---:|---:|---:|---:|---:|
| 100 | 100 | 0 | 4 / 4 ticks | 3,03 ms | 12,10 ms | 10 |
| 500 | 500 | 0 | 4 / 4 ticks | 3,49 ms | 35,74 ms | 18 |

As 1.489 e 7.243 verificações com a parede fechada, respectivamente, contam callbacks. O orçamento de 2 ms é cooperativo. Este ensaio mede muitos observadores com poucos alvos por consulta. Um rebanho denso de candidatos, perseguição com presas móveis e sons entre mobs são casos separados.

Para reproduzir em mundos planos descartáveis no NeoForge 21.1.267 com Java 21, execute `./gradlew -I examples/run.gradle runServer` para os exemplos e `./gradlew -I benchmarks/vision.gradle runServer` para os grupos de 100 e 500. O segundo comando usa o mundo vision-load-215. Os resultados detalhados acompanham o pacote. [CSV](VISAO_2_1_5.csv)

## Controle do sensor padrão de jogadores

O ensaio de perseguição foi repetido com dois clientes de protocolo e mil mobs. O controle funcional de oclusão do jogador mais próximo, visibilidade do alternativo e despertar interno e externo passou. Os clientes registraram um aviso de decodificação de pacote no login e permaneceram conectados durante a medição.

Na rodada pareada em mundos planos novos com a mesma semente (215012), a 2.1.4 e a 2.1.5 atenderam todos os 192 alertas. O p99 de reação foi de 1 e 2 ticks respectivamente, o intervalo p99 entre decisões foi de 26 ticks nas duas, e ambas acumularam fila em 199 ticks da janela de medição. O p95 do tick subiu de 52,65 para 61,38 ms. O p99 do trabalho da IA caiu de 33,73 para 8,77 ms. Na execução preliminar da 2.1.5 o p99 de reação também foi de 2 ticks. Houve apenas um par com semente igual, executado em ordem fixa. A variação pede repetições em ordem alternada antes de atribuir a diferença ao sensor. [Saída dos ensaios](CONTROLE_JOGADORES_2_1_5.txt)

O build com trackerTest passou. O teste de compatibilidade verificou as assinaturas de 37 tipos públicos preexistentes e a leitura e escrita intercaladas do mesmo arquivo de região nas duas versões. [Resultado](COMPATIBILIDADE_2_1_5.txt)
