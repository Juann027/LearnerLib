# Arquitetura do LearnerLib 2.1.7 (leitura do código em `ae2e0f1`)

Mapa dos caminhos que custam CPU no servidor. Complementa o [mapa de código-fonte](../SOURCE_CODE_MAP.md)
(que compara outros projetos) e a [API](../API.md).

## Ciclo por tick

`ChunkObservatory` assina `ServerTickEvent.Post` e chama `ObservatoryRuntime.runTick()` uma vez por tick,
na thread do servidor. Toda a mutação de mundo e de entidades acontece nessa thread.

## Agendador (`ObservatoryRuntime`)

- Agentes ficam num `TreeSet` `due` ordenado pelo tick de vencimento e por um contador de ordem.
  `wakes` (um `LinkedHashSet`) guarda agentes acordados por eventos; o laço alterna entre o mais antigo
  de `due` e o mais antigo de `wakes` para que acordes não causem inanição.
- Orçamento por tick (`Observatory.Limits`): 2 ms e 256 callbacks por padrão. O que sobra fica para o
  tick seguinte e o runtime marca o tick como `backlogged`; nesse modo o movimento expande 4 nós por
  agente em vez de 12 e reagenda a cada 2 ticks em vez de 1.
- Cada callback: se a decisão venceu, roda `update()` (sensores e o programa do agente) e escolhe o
  próximo intervalo: `nearInterval` com algo perto, `farInterval` sem. Depois avança o `Movement.Driver`.
  Agentes que estão planejando ou andando voltam para `due` no tick seguinte.
- Limite de 4096 agentes.

Consequência para medições: com centenas de agentes em movimento o teto de 256 callbacks por tick é
atingido, o tempo de IA fica limitado pelo orçamento e o custo aparece como atraso (menos metas
concluídas), não como MSPT. Por isso os benchmarks registram metas, chegadas e bloqueios ao lado do tempo.

## Sensores e memória

- Visão: `getEntitiesOfClass` na faixa `range`, até 16 candidatos por varredura em rodízio, com raycast
  de oclusão (`Environment.visibility`).
- Sinais: anéis de 256 sinais por nível; agentes com `signals` leem os sinais próximos.
- `Evidence`: observações com decaimento; grupos compartilham evidência (até 256 por grupo).
- `Blackboard`, `Cognition` (utilidade, árvore de comportamento, GOAP em `Goap`).
- Persistência opcional da memória do agente (`StoredMemory`).

## Movimento (`Movement.Driver`)

- Um driver por agente. `moveTo` inicia uma busca A* incremental (`RouteSearch`) com limite de 384 nós,
  metas a até 56 blocos, diagonais primeiro e nova tentativa só cardinal quando o limite estoura.
- O terreno é amostrado no mundo (`sample`): volume livre para o corpo, piso sólido, escadas. As
  amostras ficam em mapas `Long2Byte` **por busca** e são apagadas ao fim de cada busca; uma busca
  pode durar vários ticks.
- O caminho é seguido com atalhos (`walkableSegment`) e revalidação à frente; invalidação replaneja.
  Natação usa a navegação aquática vanilla.

## Busca de rotas (`RouteSearch`)

- A* incremental com custo por célula, modos `GROUND`, `FLY` e `SWIM`, diagonais opcionais no chão.
- Em 2.1.7 cada nó é um `record` com `BlockPos`, o mapa de melhor custo é `HashMap<BlockPos, Integer>`
  e a fronteira é `PriorityQueue`.
- `Observatory.path(Grid, ...)` roda buscas sobre grades imutáveis numa thread separada (fila de 16).
  A grade é uma cópia, então essa thread nunca toca o mundo.

## Segurança de threads

Só a busca sobre `RouteSearch.Grid` sai da thread do servidor, e a grade é um snapshot imutável. Toda
leitura de mundo do movimento e dos sensores acontece na thread do servidor.

## Pontos de custo identificados por leitura (a confirmar por profiling)

1. Alocação por nó na busca de rotas (nó, `BlockPos`, `Integer` encaixotado, entrada de `HashMap`).
2. Amostragem de terreno repetida: agentes vizinhos amostram as mesmas células em buscas separadas,
   porque o cache é por busca.
3. Buscas repetidas para a mesma meta por agentes de um grupo.
4. Reordenação do `TreeSet` a cada reagendamento.
