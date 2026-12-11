# Arquitetura do LearnerLib 2.2.0

Este documento descreve o que a 2.2.0 acrescenta à arquitetura da 2.1.7 e por quê. O estado de partida está em [AUDITORIA_BASE_2_2_0.md](AUDITORIA_BASE_2_2_0.md) e a API em [API.md](API.md#learnerlib-220-candidato-de-desenvolvimento).

## Princípios mantidos

- Um único runtime (`ObservatoryRuntime`) na thread do servidor, com orçamento cooperativo global (2.000 µs e 256 callbacks por tick por padrão). O prazo é verificado entre callbacks e não é tempo real rígido.
- O trabalho fora da thread do servidor recebe somente entradas imutáveis (`RouteSearch.Grid`) e filas limitadas. O driver de movimento roda incrementalmente no tick do servidor.
- Nenhum sistema carrega chunks. Terreno descarregado é tratado como desconhecido, nunca como seguro.
- Tudo é opt-in. Um consumidor 2.1.7 que não chama as APIs novas recebe o mesmo comportamento, exceto pelas correções de navegação descritas abaixo, que só ampliam os terrenos aceitos.

## Camadas

```
Telemetria de chunks (ActivityTracker, RegionStore, RecentActivity, ActivityField)
        │  só o mod consumidor lê; nada chega aos agentes automaticamente
        ▼
Percepção (Observatory.Agent: visão, sinais, Evidence)  ─►  Memória (Evidence + SpatialMemory)
        │                                                       │
        ▼                                                       ▼
Decisão (Cognition: árvores, utilidade; Goap; Adaptation) ◄── Aprendizado (Adaptation)
        │
        ▼
Primitivas táticas (Tactics) ── Grupo (Squad: avistamentos, reservas, papéis, rotas)
        │
        ▼
Movimento (Movement.Driver + TerrainModel + NavigationProfile)
```

## Navegação (checkpoint 2.1.8)

### Modelo de terreno

`TerrainModel` (interno ao pacote da API) substitui as regras por tipo de bloco por consultas à forma de colisão (`getCollisionShape`).

- **Piso:** o piso de uma célula é a maior altura de colisão sob a pegada do corpo, procurada desde a célula até um bloco abaixo. Escadas (retas, cantos internos e externos, todas as orientações), lajes, camadas de neve, tapetes, alçapões e caminhos de terra viram pisos com a altura real.
- **Espaço livre:** a célula é ocupável se nenhuma forma de colisão intercepta o volume do corpo acima do piso. Portas e portões abertos ficam livres para corpos que cabem na abertura; cercas e muros (colisão de 1,5) continuam obstáculos.
- **Transições:** um passo é aceito se a subida é até o `stepHeight` do perfil (ou o `jumpHeight` quando `canJump`) e a descida até `safeDrop`. Diagonais exigem que os dois vizinhos ortogonais também sejam livres, para que o corpo não corte quinas.
- **Corpos largos:** um corpo que ocupa N colunas usa uma pegada de N × N colunas. Para N par (largura entre 1 e 2), o nó fica no canto do bloco (deslocamento 0,5), o que permite passagens de duas colunas. `Movement.resolveGoal` testa as quatro variantes de canto ao resolver um destino.
- **Portas:** com `NavigationProfile.withDoors(predicado)`, portas de madeira fechadas em posições permitidas são planejadas como passáveis e abertas pelo driver ao chegar. Sem permissão continuam paredes. Portas de ferro nunca são abertas.

A escada em si não é um nó: o nó é a célula acima dela, com piso na altura do degrau. O `start()` do driver procura, numa vizinhança 3 × 3 × 3, o nó cujo piso é compatível com os pés do mob quando a célula atual não é ocupável (por exemplo, um mob parado sobre o degrau baixo de uma escada).

### Perfis por entidade

`NavigationProfile` é um record imutável (largura, altura, degrau, salto, queda segura, permissão de portas). `NavigationProfile.of(mob)` deriva os valores do mob, e o driver usa o perfil derivado quando o consumidor não define um. Voo e natação continuam nos modos próprios do driver da 2.1.x. O perfil não substitui o modo de movimento.

### Navegação dinâmica

- **Reparo local:** quando uma transição à frente fica bloqueada (bloco colocado, porta fechada), o driver busca uma ligação até pelo menos três nós depois do bloqueio, com limite de 160 expansões, antes de recorrer a uma busca completa (limite de 384 por tick, retomável).
- **Destino em movimento:** o destino só é reavaliado após 20 ticks, e só se o alvo saiu do nó resolvido (mesma cadência da 2.1.7).
- **Falhas:** destinos inalcançáveis recuam 20, 40, 80 e 160 ticks. A causa fica em `failure()` e os contadores em `diagnostics()`.
- **Rotas compartilhadas:** `RouteShare` permite que membros de um squad reutilizem uma rota recente com mesmo início e fim, depois de revalidada no tick.

### Custos

`penalty(ToIntFunction<BlockPos>)` soma de 0 a 64 ao custo de cada célula. `SpatialMemory.penalties` traduz `DANGER` e `NAVIGATION_FAILURE` lembrados nesse custo, e é assim que a memória influencia rotas sem um mapa global.

## Cognição adaptativa (checkpoint 2.2.0)

### Memória

- `Evidence`, já existente, guarda percepções efêmeras de sujeitos (visão, som, vibração, rastro) com certeza e validade. A 2.2.0 acrescenta `estimate`, que funde as observações vivas e classifica o conhecimento como `OBSERVED`, `PREDICTED`, `INFERRED` ou `SHARED`.
- `SpatialMemory` é a memória esparsa de lugares: no máximo 64 entradas por agente (limite rígido de 256), cada uma com tipo, dimensão, fonte, certeza, tick, validade, reforços e sujeito opcional por UUID. Não há referências a entidades nem mapa do mundo. Quando cheia, descarta a entrada de menor confiança.
- A persistência é opcional (`Settings.persistent()`) e usa o mesmo anexo `chunkobservatory:memory`, com listas novas opcionais. A compatibilidade nos dois sentidos foi verificada (ver [COMPATIBILIDADE_2_2_0.txt](COMPATIBILIDADE_2_2_0.txt)).

### Aprendizado

`Adaptation` mantém contagens decadentes de sucesso e falha por chave (meia-vida de 7.200 ticks, prior 2, no máximo 64 chaves). O viés vai de −1 a 1 e ajusta pontuações por `score + |score| × viés × limite`, com limite de +25% e −50%. É determinístico, barato (O(1) por consulta) e explicável por `explain`.

### Primitivas táticas

`Tactics` reúne ações de `Cognition` reutilizáveis que só usam percepção, memória e o driver. A posse do movimento é explícita: cada primitiva só para o driver se foi ela que emitiu o comando, para que primitivas compostas (seguir com investigação, retomada) não se cancelem. Pontos de busca e flanco são determinísticos a partir de uma semente.

### Grupos

`Squad` é um quadro limitado por grupo: no máximo 16 avistamentos ativos, reservas de posição com raio e validade, papéis com vagas e rotas compartilhadas. Cada membro lê o quadro inteiro (O(tamanho do quadro)) e filtra por alcance e dimensão. Não há mensagens ponto a ponto, então o custo cresce linearmente com os membros. O runtime limita a 256 squads por servidor e 4 por agente, e mantém um mapa de squads por nível.

## Inteligência espacial (checkpoint 4)

- `SpatialProfile` (perfil recente do jogador, já existente) ganhou interpretações: hotspots, corredores (pares de chunks vizinhos com transições repetidas), áreas de construção, áreas abandonadas e candidatos a território. São heurísticas sobre telemetria e não provam residência.
- `ActivityField` (interno, exposto como `ActivityMap` por `Observatory.field(level)`) agrega presença e edições por chunk com decaimento exponencial (meia-vida de 24.000 ticks), no máximo 4.096 chunks por dimensão, alimentado a cada 20 ticks por jogador (escalonado por UUID) e em cada edição já rastreada. Não há acesso a disco nem varredura de regiões, e as consultas cobrem só o raio pedido.
- A telemetria pertence ao desenvolvedor do mod. Para que um mob "saiba" algo dela, o consumidor copia o que for plausível para a `SpatialMemory` do mob, com fonte `PROVIDED`.

## Agendamento (checkpoint 4)

- A fila de agentes continua ordenada pelo instante devido (TreeSet), atendida em ordem e intercalada com despertares urgentes. Como um agente atrasado fica no início da fila, a ordem por instante devido garante que ninguém passe fome.
- **Engajamento:** `engage(ticks)` força o intervalo próximo e isenta o agente da degradação.
- **Degradação (opcional, desligada por padrão):** com `Observatory.degradation(true)` ou `/chunkobservatory degradation true`, depois de 20 ticks seguidos em que o orçamento terminou com agentes atrasados, os agentes distantes e não engajados passam a reagendar com o dobro do intervalo distante. A degradação termina após 40 ticks sem atraso. Agentes próximos e engajados não são afetados.
- `metrics()` mede decisões concluídas separadamente de callbacks agendados e registra o histograma de atraso (8 faixas) e os ticks degradados.

## Decisões e alternativas descartadas

- **A\* incremental no tick em vez de worker:** mantido da 2.1.x. O driver lê o mundo vivo durante a busca e por isso não pode rodar fora da thread do servidor. O worker `Observatory.path` continua disponível para grades imutáveis.
- **Sem modelo de escalada:** aranhas usam a pegada larga (1,4) e não escalam paredes no driver. Adicionar escalada exige outro modo de movimento e ficou para depois.
- **Sem campo global de influência por agente:** a memória é esparsa e o campo de atividade é por dimensão, compartilhado e não exposto aos agentes.
- **Degradação só por distância e engajamento, e opcional:** não reduz a frequência de agentes próximos. No ensaio de perseguição com 1.000 agentes ela dobrou o intervalo entre decisões de agentes distantes (p99 de 29 para 51 ticks) sem reduzir o MSPT, porque o orçamento já limita o custo. Por isso vem desligada e preserva o agendamento da 2.1.7.
