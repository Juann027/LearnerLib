# Resultados: 2.2.0 contra 2.1.7 e otimizações portadas

Todos os números são **medidos** no GitHub Actions (`ubuntu-latest`, 4 vCPU, Temurin 21.0.13) com o
mesmo harness de [METODOLOGIA.md](METODOLOGIA.md). Comparações pareadas usam o workflow `Compare`
(4 rodadas ABBA). Células: mediana base → candidato, variação mediana e intervalo entre rodadas.
Razões derivadas (por chegada) estão marcadas como tal.

## 1. A 2.2.0 como o Juan a entregou (`89199db`) contra a 2.1.7

Compare `48930805266`: base `phase/benchmark-infrastructure` (2.1.7 + harness, `20e20f2`) contra
`phase/2.2.0-integration` (`c01c913` = `89199db` + harness, sem mudança de comportamento).

| Cenário | Chegadas | Buscas de rota | Tempo de IA | MSPT | MSPT p99 |
|---|---|---|---|---|---|
| wander 250 | 1026 → 1120 (+9%) | -76% | -3% (ruído) | ruído | ruído |
| wander 500 | 896 → 1130 (+26%) | -82% | -2,5% (ruído) | +4,9% (-0..+8) | ruído |
| wander 1000 | 903 → 1140 (+26%) | -80% | -6,9% (-8..-3) | +2,1% (ruído) | -5% (ruído) |
| converge 250 | 558 → 596 (+6%) | -78% | ruído | +4% (ruído) | +11% (ruído) |
| converge 500 | 507 → 570 (+13%) | -67% | +5,8% (-0..+11) | +3% (ruído) | ruído |
| converge 1000 | 587 → 713 (+22%) | -77% | +3,3% (+2..+9) | **+11,6% (+4..+15)** | +12% (+1..+18) |

Leitura:

- A 2.2.0 faz 67 a 82% menos buscas completas de rota, porque repara trechos localmente, recua após
  falhas e reaproveita resultados. Mesmo assim o tempo de IA fica parecido: cada passo de movimento
  custa mais com o terreno avaliado por geometria de colisão, como o handoff já registrava.
- A 2.2.0 cumpre 6 a 26% mais objetivos, sem nenhuma rota bloqueada.
- Em `converge` com 1000 agentes o tick médio subiu 11,6% nas 4 rodadas dessa comparação. Uma
  segunda comparação não confirmou a alta (seção 1.1).
- No perfil JFR com 1000 agentes (CI `48930805407`), o LearnerLib aparece em 11 a 12% das amostras
  da thread do servidor, contra cerca de 7% na 2.1.7 otimizada.

Comparação com o `PathNavigation` do vanilla nos mesmos objetivos (CI `48930805407`, não pareada):
com 1000 agentes em wander, a 2.2.0 chega 1129 vezes e o vanilla 4239 (420 falhas). Como o teto
de 256 atendimentos por tick faz agentes adiados pararem, a 2.2.0 sem as otimizações da seção 2
cumpre bem menos objetivos que o vanilla sob essa carga.

### 1.1 Investigação do tick em `converge` 1000

O harness passou a medir também o tempo dentro do tick dos próprios porcos (física, colisões e
lógica do vanilla), a distância andada e quantos ticks de porco terminam encostados numa parede
(`entity_ms`, `walked`, `wall_ticks`). Nova comparação pareada da mesma 2.2.0 contra a 2.1.7
(Compare `48932690039`, base `20e20f2`, candidato `3f11835`, sem mudança de comportamento):

| Cenário | MSPT | Tempo de IA | Tick dos porcos | Distância andada | Ticks contra parede |
|---|---|---|---|---|---|
| wander 500 | +1,8% (+0..+5) | -4,4% | 4,08 → 4,25 ms (+4,0%) | +20,7% | +58,7% |
| wander 1000 | +0,5% (-3..+7) | -4,2% | 7,87 → 8,05 ms (+1,6%) | +20,3% | +75,7% |
| converge 250 | +10,2% (-9..+21) | +4,6% (ruído) | +8,1% (-4..+18) | +4,7% | +22,8% |
| converge 500 | +0,3% (ruído) | -0,9% | +1,2% (ruído) | +10,5% | +30,4% |
| converge 1000 | +1,7% (-9..+12) | -3,5% | 9,45 → 9,48 ms (+2,7%, ruído) | +18,2% | +52,9% |

Leitura:

- O tick dos porcos é 80 a 85% do tick do servidor com 500 e 1000 agentes. O tempo próprio do
  LearnerLib fica em torno de 1 ms e não muda entre as versões.
- A alta de 11,6% em `converge` 1000 não se repetiu: na segunda comparação a variação foi de +1,7%
  com intervalo de -9 a +12%. Não há evidência de regressão de custo no código da 2.2.0; o resultado
  fica registrado como **não confirmado**, e as duas comparações continuam valendo como estão.
- Os porcos da 2.2.0 andam 5 a 21% mais e passam 23 a 76% mais ticks encostados em paredes. Por
  bloco andado, o contato com paredes sobe cerca de 43% em wander 1000 (razão derivada: 4818/10 530
  contra 8322/12 670). Isso não pesa no tick. Com o rumo mantido da seção 2, o contato por bloco
  volta a 0,46, o mesmo da 2.1.7, então o excesso parece vir dos porcos parados ou empurrados
  enquanto esperam a vez, e não do traçado das rotas. Isso é uma hipótese, não foi medido à parte.

## 2. Otimizações portadas para a 2.2.0 (`phase/2.2.0-navigation-performance`)

### Busca de rotas sem alocação por nó

A mesma técnica da 2.1.7 ([RESULTADOS_NAVEGACAO.md](RESULTADOS_NAVEGACAO.md)), mantendo o que a
2.2.0 acrescentou à busca: quedas mais fundas (`maxDrop`), heurística vertical e contagem de
expansões. `RouteEquivalenceTest` compara com uma cópia intacta da busca da 2.2.0, agora com
`maxDrop` de 1 a 6 e conferindo também as expansões: idêntica em 4000 de 4000 casos (CI). O
microbenchmark no CI mediu 14 517 → 10 221 ns por busca (-29,6%) e 15 281 → 10 341 bytes (-32,3%).

### Rumo mantido para rotas adiadas

Como na 2.1.7: sob atraso do agendador, uma rota em `MOVING` não atendida mantém por até 4 ticks o
último alvo de waypoint validado, sem ler terreno nem mudar o plano. A versão da 2.2.0 também
mantém o rumo no tick intermediário sem nada a atender, que a versão da 2.1.7 deixava passar.

### Efeito medido

Compare `48931158450`: base `phase/2.2.0-integration` (2.2.0 + harness) contra
`phase/2.2.0-navigation-performance`.

| Cenário | Chegadas | Tempo de IA | Buscas | MSPT | MSPT p99 |
|---|---|---|---|---|---|
| wander 100 | 474 → 453 (-2,8%, -6..-0) | -8,9% | +7% | ruído | -10% |
| wander 250 | 1133 → 1116 (ruído) | -4,0% (-7..-1) | ruído | ruído | ruído |
| wander 500 | 1133 → 1883 (+68%) | +2,3% (ruído) | +9% | +2,2% (+1..+7) | ruído |
| wander 1000 | 1137 → 3836 (+238%) | **+23,5% (+16..+26)** | +82% | +5,3% (-0..+10) | ruído |
| converge 250 | 595 → 606 (ruído) | -7,3% (-11..-4) | ruído | -2,5% (-7..-1) | ruído |
| converge 500 | 576 → 948 (+66%) | -11,2% (-13..-9) | -21% | -3,6% (-5..-2) | -5,4% (-7..-2) |
| converge 1000 | 728 → 2175 (+198%) | +7,6% (+5..+10) | +9% | +2,5% (ruído) | -10% (ruído) |

Leitura:

- Com 500 e 1000 agentes a 2.2.0 passa a cumprir 1,7 a 3,4 vezes mais objetivos.
- Com 1000 agentes em wander o tempo de IA sobe 23,5%, para cerca de 1,0 ms por tick, ainda abaixo
  do orçamento de 2 ms. A causa é o trabalho que antes não acontecia: cada chegada gera um objetivo
  novo e uma busca nova (+82% de buscas). O tempo de IA por chegada cai cerca de 64% (0,819 ms /
  1137 contra 1,006 ms / 3836 na mesma janela; razão derivada).
- O MSPT sobe até 5% em wander porque mais porcos andam (física do vanilla); em converge 250 e 500
  ele cai.
- Abaixo de 250 agentes o agendador não entra em atraso e só a busca mais barata atua. Em wander 100
  as chegadas caíram 2,8% (intervalo -6..-0); a busca é idêntica por teste, então a diferença deve
  vir da ordem de serviço do agendador, mas isso não foi verificado.

Repetição com as novas colunas do harness (Compare `48933600599`, base `3f11835`, candidato
`62d2690`): chegadas +235% em wander 1000 e +198% em converge 1000, tempo de IA +18,2% (+15..+26) em
wander 1000, MSPT entre -0,5% e +1,7%. Os porcos andam 2 a 3 vezes mais (+210% em wander 1000) e o
tempo do tick deles fica igual (8,07 → 8,05 ms; +1,6% em converge 1000). Os ticks contra parede
sobem 113% em wander 1000, menos que a distância: por bloco andado caem de 0,68 para 0,46 (razão
derivada).

**Decisão:** mantidas as duas otimizações. A troca (mais tempo de IA dentro do orçamento em troca de
muito mais objetivos cumpridos) está declarada acima e no PR.

## 3. Próximos alvos

1. Contato com paredes: separar no harness os contatos de porcos parados e em movimento, para
   confirmar ou descartar a hipótese da seção 1.1.
2. Repetir a comparação com o vanilla (`pathnav`) sobre a 2.2.0 otimizada.
3. Buscas repetidas em grupos (`converge`): a 2.2.0 já tem `RouteShare` para squads; o harness ainda
   não usa squads.
