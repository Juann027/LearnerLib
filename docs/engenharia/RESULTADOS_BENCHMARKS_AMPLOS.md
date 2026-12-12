# Benchmarks amplos: outros corpos, terrenos e água (PR 6)

Etapa 6 do plano, feita junto com a etapa de colisões no mesmo PR. Tudo abaixo foi medido no GitHub Actions (4 CPUs, runner compartilhado). Pareado = Compare com as duas builds alternadas na mesma máquina; 1 repetição = Scale, só para ordem de grandeza.

## O que o harness ganhou

- `OBS_WORK_ENTITY`: qualquer `PathfinderMob` (testados porco, galinha e golem de ferro).
- `OBS_WORK_TERRAIN`: `walls` (referência), `rough` (degrau de um bloco, duas lajes e um buraco de um bloco de fundo em cada célula 8 x 8) e `water` (rough mais uma poça 2 x 2 de um bloco de fundo).
- A fase `pathnav` (navegação vanilla com os mesmos objetivos) mantém o `FloatGoal`, que todo mob vanilla tem. A fase do LearnerLib remove todos os goals.
- Contadores de rota: tempo-limite de waypoint, rotas achadas bloqueadas, reparos locais e retentativas cardinais.

## Contra a navegação vanilla (1 repetição, build final aa61d7d)

| Cenário | Objetivos abandonados, LearnerLib | Abandonados, vanilla | Parede por bloco andado, LearnerLib | Vanilla |
|---|---|---|---|---|
| Porco, terreno acidentado | 0% | 14–41% | 0,60–0,86 | 0,99–1,34 |
| Porco, água (wander) | 0% | 27% | 0,71–0,89 | 1,06–1,28 |
| Golem de ferro, paredes | 0% | 52–79% | 0,56–1,20 | 1,05–1,38 |

- Chegadas: golem 1,7–2,5x as da vanilla; porco na água +5 a +10%; porco em terreno acidentado +24 a +31% em grupo.
- Exceção: porco em terreno acidentado, wander 500, a vanilla chega a 7% mais destinos. Ela desiste de 15% dos objetivos logo e passa para outro mais perto; o LearnerLib chega a todos que pega.
- O golem custa 2,3 a 3,7x o tempo de IA do porco (o corpo 1,4 x 2,7 tem menos espaço livre e faz 2 a 6 buscas por objetivo).
- Galinha (Scale anterior, 10eaf38): contato com parede quase zero e chegadas iguais ou maiores que as da vanilla.

## Correção 1: tempo-limite que vê progresso (mantida)

Medido antes: tempo-limite de waypoint causava 58% das buscas do porco e 80% das do golem. O limite antigo (6 ticks por bloco) supõe 0,167 bloco/tick, e um porco anda cerca de 0,18; qualquer empurrão estourava o limite.

Agora o waypoint só expira se o mob ficar 6 ticks sem se aproximar 0,05 bloco dele, com teto de 3x o limite. Pareado (Compare 49026213656, 100/500, 2 rodadas): tempo-limite −36 a −50%, buscas −7 a −33%, IA −6 a −10% com 100 agentes, objetivos iguais ou melhores (exceto converge 500 com −1,8%).

## Correções 2a a 2d: dar passagem num waypoint ocupado (rejeitadas)

Dos tempo-limites restantes, 82–98% acontecem com outro mob em cima do waypoint. Uma busca nova não vê entidades e devolve a mesma rota, então testei esperar em vez de replanejar:

| Variante | Buscas | Problema medido |
|---|---|---|
| 2a: continuar empurrando | −8 a −29% | parede +6 a +20%, objetivos converge −1,4% |
| 2b: esperar 3 ticks ou pular para o próximo waypoint | −10 a −33% | wander 100: objetivos −3,9%, parede +18,5% |
| 2c: só esperar | −10 a −30% | converge 500: objetivos −3,7% |
| 2d: esperar só se o outro mob estiver andando | −8 a −28% | parede +7 a +10%, converge 500 objetivos −1,7% |

As buscas economizadas são baratas nesse cenário (o tempo de IA quase não caiu), e todas as variantes custaram objetivos ou contato com parede além do ruído. Pela regra de não trocar inteligência por desempenho, nenhuma ficou.

## Água: porcos se afogavam (bug corrigido)

O primeiro Scale na água parou com um porco morto. Causa: um corpo que anda e é empurrado para uma poça funda afunda até o fundo, com os pés um bloco abaixo da margem. Nenhuma rota começa ali e, sem `FloatGoal`, ele se afoga. Agentes bloqueados ou já chegados só eram atendidos a cada decisão, então afundavam entre um atendimento e outro.

Correção: com um objetivo dado, o driver segura o pulo enquanto o corpo está em lava ou mais fundo na água do que consegue ficar em pé, como o `FloatGoal` faz. O runtime atende esse corpo a cada tick enquanto ele estiver na água funda. Resultado (Scale 49032674415): nenhum afogado e objetivos bloqueados 34% → 0% (100) e 15% → 0% (500).

Isso muda o comportamento padrão só na água funda, onde antes o agente morria. Consumidores que mantêm o `FloatGoal` também continuam funcionando (os dois só pedem pulo).

## Matriz final da etapa contra o PR 5 (pareado)

Compare 49034505869 (100 a 2.000, 3 rodadas) e 49034421847 (4.000, 2 rodadas), base 46e7d27 (PR 5), candidato aa61d7d.

| Métrica | Efeito |
|---|---|
| Ticks com contato de parede | −17 a −42% em todas as células |
| Objetivos | +1 a +6% até 1.000; 2.000 e 4.000 entre −0,8 e +1,6% |
| Buscas | −29% (100) a −1% (4.000) |
| Agentes travados por 40 ticks, 4.000 | 62 → 27 (converge), 122 → 40 (wander) |
| MSPT | ruído na maioria; converge 1.000 +3,3% (+1..+5) e 2.000 +4,1% (+1..+7); 4.000 p99 wander −9,8% |
| Tempo de IA | ruído até 1.000; converge 2.000 +11,8% (+1..+21, faixa larga), 4.000 +1,7 e +4,1% |

## Limitações

- A comparação com a vanilla tem uma repetição por cenário.
- O aumento de tempo de IA entre 2.000 e 4.000 agentes não foi isolado. Candidatos: rotas seguidas por mais tempo em vez de replanejadas, e o teste de fluido por atendimento.
- Em grupo, porcos ainda se sobrepõem mais que na vanilla (ver RESULTADOS_COLISOES.md); espaçamento de formação fica para a etapa de grupos, opt-in.
- O golem tem contato com parede alto em grupo com 500 agentes (1,20 por bloco).
