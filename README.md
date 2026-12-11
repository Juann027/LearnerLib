# LearnerLib

LearnerLib é o novo nome do Chunk Observatory. O ID NeoForge continua sendo `chunkobservatory`. A API Java, os comandos e o caminho dos dados do mundo continuam compatíveis. Os relatórios anteriores usam o nome da versão avaliada.

Biblioteca generalista de **IA, percepção, memória e navegação para mobs** no Minecraft 1.21.1, com NeoForge 21.1.267 ou posterior na série 21.1 e Java 21. É distribuída como mod e roda no servidor dedicado ou integrado.

A mesma API atende animais que procuram abrigo, companheiros que acompanham o jogador, NPCs que patrulham, chefes que alternam táticas e criaturas de terror que investigam pistas. Cada mod consumidor escolhe os componentes e ativa a IA nas suas entidades. O observatório de chunks fornece dados de atividade e contexto espacial no mesmo JAR.

A versão 2.1.7 acrescenta rotas por escadas retas secas para mobs de até 0,98 bloco de largura. [Resultados de navegação](docs/ESCADAS_2_1_7.md).

### 2.2.0-dev (candidato de desenvolvimento, não publicado)

O ramo `phase/2.2.0-adaptive-intelligence` traz recursos opcionais e compatíveis com a 2.1.7:

- Navegação pela geometria de colisão: escadas em qualquer orientação e em canto, lajes, neve, tapetes, alçapões, portas e portões abertos, quedas seguras, corpos largos e portas com permissão.
- Perfis de navegação por entidade.
- Memória espacial esparsa e aprendizado limitado e explicável por resultados.
- Estimativas que separam observação, previsão e inferência.
- Primitivas táticas reutilizáveis e grupos limitados.
- Interpretações espaciais da telemetria.
- Degradação opcional do agendador sob sobrecarga.

Veja o [changelog](CHANGELOG.md), a [API](docs/API.md#learnerlib-220-candidato-de-desenvolvimento), a [arquitetura](docs/LEARNERLIB_2_2_0_ARCHITECTURE.md), a [validação](docs/LEARNERLIB_2_2_0_VALIDATION.md) e as [limitações](docs/LIMITATIONS.md). O JAR desse ramo é `learnerlib-2.2.0-dev.jar`. A última versão publicada continua sendo a 2.1.7.

## Instalação e uso

Baixe `learnerlib-2.1.7.jar` nas [releases do GitHub](https://github.com/Juann027/LearnerLib/releases) e coloque-o na pasta `mods`. Para atualizar uma instalação do Chunk Observatory, substitua o JAR anterior antes de iniciar o jogo. Os comandos exigem nível de permissão 2.

| Comando | Resultado |
| --- | --- |
| `/chunkobservatory profile <uuid>` | Perfil ativo, hipótese de residência e tamanho do território. |
| `/chunkobservatory status` | Agentes, callbacks, duração da IA e pressão da fila. |
| `/chunkobservatory budget <micros> <callbacks>` | Ajusta o orçamento de IA da sessão. O padrão é 2000 µs e 256 callbacks. |
| `/chunkobservatory degradation <true\|false>` | 2.2.0-dev: liga ou desliga a degradação de agentes distantes sob sobrecarga (desligada por padrão). |
| `/chunkactivity` | Totais no chunk da origem do comando. |
| `/chunkactivity player <uuid>` | Atividade de um jogador, inclusive offline, no chunk atual. |
| `/chunkactivity at <chunkX> <chunkZ>` | Totais no chunk indicado na dimensão atual. |
| `/chunkactivity at <chunkX> <chunkZ> player <uuid>` | Atividade individual no chunk indicado. |

Use coordenadas **de chunk**, como `/chunkactivity at -1 0` para a faixa de blocos X = −16 a −1 e Z = 0 a 15. Para consultar outra dimensão, use, por exemplo, `/execute in minecraft:the_nether run chunkactivity at -1 0`.

A presença usa a posição no fim de cada tick do servidor, inclusive para jogadores parados ou AFK. Espectadores e `FakePlayer` do NeoForge são excluídos. Os segundos exibidos são uma conversão nominal a 20 TPS. No total, dois jogadores presentes durante 20 ticks somam 40 ticks.

O contador de colocação usa eventos de colocação aceitos e atribui cada posição ao chunk do bloco. Uma porta pode somar dois blocos. Alterações de propriedades do mesmo tipo de bloco, como juntar duas lajes, ficam fora do contador. O contador de quebra usa eventos de quebra não cancelados no ponto em que o mod os recebe. Um bloco modificado pode recusar a remoção depois do evento. Explosões, comandos e automações que operam sem um jogador real ficam fora dessas métricas.

Os binários ficam em `<mundo>/chunk_observatory/`. O mod solicita gravação a cada 600 ticks e no salvamento do Overworld, e aguarda a gravação final na parada normal. Uma queda abrupta pode perder dados ainda pendentes. Se uma região falhar, o mod registra o erro e retenta nos próximos lotes, preservando o arquivo anterior. Se a falha persistir até o encerramento, os deltas dessa região podem ser perdidos. A fila de alterações e o buffer de recuperação aceitam até 16.384 pares distintos de chunk e jogador cada. Ao encher, continuam somando aos pares existentes e registram quantas atualizações ou registros novos foram descartados. A pasta é específica deste mod. O histórico de `chunk_activity_info/` e as integrações com a API do original exigiriam um importador ou adaptador.

## Biblioteca de IA

A integração é opt-in por entidade. O observatório acrescenta percepção e evidência com decaimento, perfis de atividade por jogador, árvores de comportamento, utilidade, GOAP incremental, A* incremental e assíncrono, movimento e um diretor opcional de encontros. Consulte o [guia de integração](docs/API.md), a [arquitetura](docs/ARCHITECTURE_PROPOSAL.md) e a [pesquisa](docs/RESEARCH_REPORT.md). Os ensaios atuais medem [carga ociosa](docs/BENCHMARK_RESULTS.md), [perseguição](docs/CHASE_RESULTS.md) e [navegação comparativa](docs/NAVIGATION_RESULTS.md). O [plano de comparação](docs/BENCHMARK_PLAN.md#compara%C3%A7%C3%A3o-entre-bibliotecas) define os critérios para confrontar bibliotecas.

Os arquivos de região v1 são lidos normalmente. Observações da entidade e perfis recentes usam attachments NeoForge próprios. O perfil mede comportamento no jogo por UUID e dimensão, é salvo no mundo e não é enviado a serviços externos.

## Análise do TrackingActivityByChunk

Análise estática do código no RAR. O impacto sobre MSPT, memória e disco depende do mundo e da carga.

| Código do original | Comportamento e consequência |
| --- | --- |
| `ChunkActivityTracker.onInitialize`, callback de tick | Usa `System.nanoTime()` como gatilho de aproximadamente um segundo, inspeciona a posição naquele instante e credita exatamente um segundo. Atribui o intervalo inteiro a um único chunk, pode perder passagens curtas e, quando há um intervalo maior entre amostras, ignora o tempo excedente. |
| `ChunkActivityTracker.onInitialize`, `UseBlockCallback` | Incrementa o contador em interações do botão de uso, antes de confirmar colocação, no chunk em que o jogador está. Abrir um baú pode virar colocação. Colocar do outro lado de uma divisa pode ser atribuído ao chunk errado. A interação some se o chunk ainda não tem registro de presença. |
| `ChunkActivityMap.getOrCreateChunkMap`, `load` e `save` | O primeiro acesso pode carregar e regravar a dimensão inteira no caminho do tick ou da interação. A leitura mantém arrays comprimido e descomprimido durante a decodificação. A gravação monta a serialização inteira em um buffer antes de compactá-la. |
| `MinecraftServerMixin.endSave` | Cada salvamento percorre todas as dimensões abertas e regrava todos os chunks registrados, inclusive os inalterados. Serialização, GZIP e disco rodam na thread do servidor. O custo cresce com o histórico total mesmo que só um chunk tenha mudado. |
| `ChunkActivityInfo` e `ChunkActivityMap` | O histórico inteiro de cada dimensão acessada permanece na memória, com mapas concorrentes e valores encaixotados por jogador. O total de duração também percorre a coleção de jogadores do chunk a cada consulta. |
| `ChunkActivityMap.load`, `datafile` e `save` | O arquivo final é truncado antes de gravar. Uma falha de leitura retorna um mapa vazio, que o primeiro acesso tenta salvar sobre o arquivo anterior. O nome no disco usa só o caminho do identificador, o que permite colisões entre dimensões com namespaces distintos. O campo de versão do registro é lido sem validação. |
| `ChunkActivityInfo(LevelChunk)` | O heightmap opcional aumenta memória e disco e exige acessar o chunk. Guarda o array bruto sem cloná-lo, deixando o suposto retrato inicial sujeito a mudanças no array interno do Minecraft. |

## Custo da nova implementação

- A checagem de presença percorre os jogadores a cada tick. Em relação à amostragem do original, são mais checagens de posição para obter granularidade de tick. Um jogador que permanece no mesmo chunk exige apenas leitura da visita atual e comparação de posição. Os deltas são acumulados na transição, na saída e no envio do lote para gravação.
- Uma única thread de I/O processa os lotes em ordem. O histórico fica no disco em arquivos por região de 32 × 32 chunks. Cada lote lê e regrava só as regiões alteradas, uma região por vez. O custo em disco ainda cresce com o histórico dentro das regiões alteradas e com a quantidade de regiões espalhadas que receberam atividade.
- O arquivo temporário é sincronizado antes da substituição atômica. Cabeçalho, versão, chaves duplicadas e tamanho dos registros são validados. A consulta solicita uma região e inclui dados ainda pendentes de gravação. O rastreador usa coordenadas e eventos, sem carregar chunks para ler heightmaps.

## Compilar e testar

No Windows, execute `.\gradlew.bat build`. No Linux ou macOS, execute `./gradlew build`. O JAR fica em `build/libs/`.

`build` também executa os testes JUnit de `src/test` (`./gradlew test` os executa isoladamente). Os ensaios de servidor dedicado (navegação, geometria, validação, demonstração, desempenho) estão descritos no [plano de ensaios](docs/BENCHMARK_PLAN.md#ensaios-da-220).

`trackerTest` faz parte de `build` e verifica atribuição de presença em transições, coordenadas negativas, separação por dimensão e UUID, deltas pendentes durante a gravação, reabertura de dados, preservação de região inalterada, recuperação após restauração de região corrompida e registro das rotas do comando no barramento NeoForge.
