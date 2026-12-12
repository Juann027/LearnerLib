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
- Regressão a acompanhar: em `converge` com 1000 agentes o tick médio sobe 11,6% de forma
  consistente nas 4 rodadas. Nos outros cenários a variação de MSPT fica dentro do ruído.
- No perfil JFR com 1000 agentes (CI `48930805407`), o LearnerLib aparece em 11 a 12% das amostras
  da thread do servidor, contra cerca de 7% na 2.1.7 otimizada.

Comparação com o `PathNavigation` do vanilla nos mesmos objetivos (CI `48930805407`, não pareada):
com 1000 agentes em wander, a 2.2.0 chega 1129 vezes e o vanilla 4239 (420 falhas). Como o teto
de 256 atendimentos por tick faz agentes adiados pararem, a 2.2.0 sem as otimizações da seção 2
cumpre bem menos objetivos que o vanilla sob essa carga.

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

**Decisão:** mantidas as duas otimizações. A troca (mais tempo de IA dentro do orçamento em troca de
muito mais objetivos cumpridos) está declarada acima e no PR.

## 3. Próximos alvos

1. A regressão de MSPT da 2.2.0 em `converge` 1000 (+11,6%): perfilar o custo por passo de
   movimento da avaliação de terreno por colisão, como o handoff sugere (cache de validade de
   segmentos por estado dos blocos).
2. Repetir a comparação com o vanilla (`pathnav`) sobre a 2.2.0 otimizada.
3. Buscas repetidas em grupos (`converge`): a 2.2.0 já tem `RouteShare` para squads; o harness ainda
   não usa squads.
