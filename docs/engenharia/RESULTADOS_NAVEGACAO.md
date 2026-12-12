# Resultados: desempenho de navegação

Branch `phase/navigation-performance`. Cada mudança abaixo foi medida contra a base anterior no
mesmo runner, com o workflow `Compare` (rodadas pareadas ABBA, 4 rodadas, mesmo harness copiado
para as duas versões). As células trazem mediana base → candidato, variação mediana e o intervalo
entre as rodadas (mínimo..máximo). Ambiente: GitHub Actions `ubuntu-latest`, 4 vCPU, Temurin 21.0.13.
Tudo aqui é **medido**, salvo onde o texto diz outra coisa.

## 1. Busca de rotas sem alocação por nó (`29421e8`, ajuste em `5e01c03`)

**Hipótese:** cada nó do A* era um objeto `Node` numa `PriorityQueue` e num `HashMap` de `Long`
encaixotado; o custo de alocação e de hashing domina a busca.

**Mudança:** nós em arrays paralelos, heap binário de índices que reproduz exatamente a ordem da
`PriorityQueue` original (estimativa crescente, custo decrescente no empate), mapa
`Long2IntOpenHashMap` pré-dimensionado.

**Correção:** `RouteEquivalenceTest` (no `trackerTest`, roda em todo CI) compara a busca nova com a
cópia intacta da 2.1.7 em 4000 casos aleatórios com densidade de obstáculos de 0 a 70%: mesmos
estados por fatia, mesma rota, mesmo número de nós e mesma sequência de consultas ao terreno.
Resultado: idêntica em 4000 de 4000 (1693 rotas encontradas, 161 inalcançáveis, 2146 no limite).

**Microbenchmark isolado** (`./gradlew routeBench`, 2000 buscas, 15 rodadas alternadas, CI
`48922750418`): 15 939 → 11 520 ns por busca (-27,7%), 15 297 → 11 004 bytes alocados por busca
(-28,1%). O mapa pré-dimensionado (64) mediu localmente mais -10% de tempo; ainda sem confirmação no CI.

**No servidor** (Compare `48922750362`, base `20e20f2`): tempo de IA -5% (500) a -9% (1000) em
wander e -13% em converge com 1000; MSPT dentro do ruído; mesmos objetivos e chegadas.

**Decisão:** mantida. Ganho real, mas pequeno no tick inteiro, porque a busca é uma fração do
custo do LearnerLib.

## 2. Rumo mantido para rotas adiadas pelo orçamento (`5e01c03`)

**Hipótese (da linha de base):** com 500 ou mais agentes o agendador atinge o teto de 256
atendimentos por tick e adia rotas. O `MoveControl` do vanilla para o mob após um tick sem novo
alvo, então agentes adiados ficam parados, e cada parada gera replanejamento.

**Mudança:** quando o agendador está em atraso, cada `Driver` em `MOVING` que não foi atendido no
tick reafirma o último alvo de waypoint que `follow()` validou, por no máximo
`Movement.STEER_TICKS` (4) ticks. Não lê terreno nem muda o plano; chegada, obstáculos e o próximo
waypoint continuam sendo verificados só no atendimento normal. Sem atraso, nada muda.

**Medido** (Compare `48924059108`, base `91d53d2`, candidato `5e01c03`):

| Cenário | Chegadas | Tempo de IA médio | Buscas de rota | MSPT médio |
|---|---|---|---|---|
| wander 250 | 1030 → 1020 (-1%, ruído) | 0,722 → 0,645 ms (-12%) | +2% (ruído) | -2,7% |
| wander 500 | 908 → 1774 (+99%) | 0,935 → 0,691 ms (-27%) | -54% | +0,5% (ruído) |
| wander 1000 | 892 → 3734 (+320%) | 1,013 → 0,858 ms (-16%) | -52% | +4,8% (+4..+9) |
| converge 250 | 562 → 557 (ruído) | 0,750 → 0,615 ms (-17%) | -8% | -6,4% |
| converge 500 | 497 → 908 (+83%) | 1,059 → 0,751 ms (-28%) | -34% | -6,9% |
| converge 1000 | 596 → 2102 (+253%) | 1,068 → 0,844 ms (-22%) | -57% | -2,4% (ruído) |

Nenhuma rota bloqueada e nenhum porco perdido em nenhuma rodada. A arena de exemplos do servidor
dedicado (visão, memória, movimento e exemplos do mod) continua passando.

**Leitura:** com 1000 agentes o mesmo servidor agora cumpre 3,5 a 4,2 vezes mais objetivos de
navegação gastando menos tempo de IA. O tempo de IA por chegada caiu cerca de 80% em wander 1000
(1,013 ms / 892 contra 0,858 ms / 3734 na mesma janela; razão derivada das medições acima). O aumento de 4,8% no MSPT em wander 1000 é a física do vanilla de porcos que
agora andam em vez de ficar parados, não trabalho do LearnerLib; em converge o MSPT caiu.

**Troca:** um mob adiado segue por até 4 ticks rumo a um waypoint validado antes, sem nova checagem
de obstáculo. Em mundo estático isso é o mesmo que o atendimento faria. Se um bloco aparecer no
caminho nesses ticks, a colisão do vanilla impede atravessá-lo e o próximo atendimento replaneja.

**Decisão:** mantida.

## 3. Perfil depois das duas mudanças

JFR no servidor dedicado, 1000 agentes em wander, só a fase LearnerLib (CI `48924058979`,
`benchmarks/tools/jfr_focus.py`): o LearnerLib aparece em **6,9%** das amostras da thread do
servidor. O resto é o próprio Minecraft: leitura de blocos para colisão (`PalettedContainer.get`
16%), cache de chunks, colisões e IA vanilla dos mobs. Dentro do LearnerLib, o maior peso é
`Movement$Driver.advance`/`follow` (consulta ao cache de amostras e ao terreno), depois a busca.

Consequência: novas otimizações do LearnerLib podem tirar no máximo alguns por cento do tick nesse
cenário. O ganho grande disponível é de comportamento por custo (mais objetivos cumpridos pelo mesmo
orçamento), como no item 2, e de evitar trabalho redundante em grupos.

## Rejeitado ou adiado

- Aumentar o teto de 256 atendimentos: daria mais tempo de IA por tick e mudaria o contrato de
  orçamento do mod; não testado, precisa de decisão do Juan.
- Paralelizar a busca de rotas: o perfil mostra a busca abaixo de 2% do tick; o risco de thread
  safety não se paga hoje.
