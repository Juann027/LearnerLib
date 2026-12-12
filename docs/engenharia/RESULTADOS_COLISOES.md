# Colisões e aglomeração (ramo `phase/2.2.0-crowding`)

Medições no GitHub Actions (4 vCPU, Temurin 21), arena do harness de workload com porcos. Medido, estimado e teórico estão separados; resultados dentro do ruído não contam como ganho. Nenhuma colisão foi desligada e a física vanilla não foi alterada.

## O que mudou

| Commit | Mudança | Padrão alterado? |
|---|---|---|
| 7905aa1, fdb7d2a, 54a2b68 | Harness: contatos com parede por atividade do agente (andando, esperando atendimento, planejando, parado no destino, bloqueado), porcos sobrepostos, porcos travados, sobreposição por atividade e por grupo | Só o harness |
| 1fd4067 | Workflow Scale aceita a lista de fases | Só CI |
| bea806b | Em uma curva, o agente só deixa o waypoint a até 0,63 bloco se o segmento até o próximo waypoint estiver livre para o corpo inteiro; senão vai até 0,3 bloco | Sim, comportamento interno: o agente não corta quinas que o corpo não passa |

## Diagnóstico (medido)

- Cerca de 90% dos contatos com parede acontecem com o agente andando com rumo (Scale 49019183640). Esperar atendimento só pesa a partir de 2.000 agentes.
- A causa principal: o agente aceitava o waypoint de uma curva a 0,63 bloco e já virava para o próximo; com 0,9 de largura, o porco raspava a quina.
- A fase `vanilla` do harness usa a IA própria dos porcos (passeiam pouco e param muito), então não serve de referência. A referência justa é `pathnav`: `PathNavigation` vanilla com os mesmos objetivos.

## Resultados

Correção da curva, pareado (Compare 49019896869, 100 a 2.000 agentes, 3 rodadas):

| Métrica | Efeito |
|---|---|
| Ticks com contato de parede | −21 a −39% em todas as células |
| Distância andada | +1 a +2% |
| Objetivos | +0 a +2,4% |
| Mediana até a chegada | igual ou até −4% |
| Tempo de IA | ruído, exceto wander 2.000 com +3,6% (+3..+10) |

4.000 agentes, pareado (Compare 49023176182, 2 rodadas): contatos com parede −22,5% (converge) e −34,7% (wander); porcos travados por 40 ticks 66 → 31 e 118 → 36; objetivos, chegada, IA e MSPT iguais. Sobreposição +0,1 ponto (2,6 → 2,75% e 1,2 → 1,3%).

Contra navegação vanilla com os mesmos objetivos (Scale 49021379986, 1 repetição):

| | LearnerLib | `pathnav` |
|---|---|---|
| Contatos com parede por bloco andado | 0,30–0,60 | 0,60–0,92 |
| Objetivos desistidos (bloqueados) | 0 | 7–38% |
| Porcos sobrepostos, wander | 3,2–7,1% | 5,8–7,1% |
| Porcos sobrepostos, converge | 5,9–10,9% | 4,1–8,3% |

## Sobreposição entre agentes (medido, Scale 49022788242)

- No passeio livre (wander), a sobreposição é igual ou menor que a da navegação vanilla.
- Em grupo (converge), é maior, e 73–86% das sobreposições do LearnerLib (88–94% na vanilla) são entre membros do mesmo grupo de 25 andando juntos para posições de formação a 2 blocos. A navegação vanilla desiste de 35–38% desses objetivos, então menos porcos chegam a se apertar na formação.
- Porcos parados que são sobrepostos incluem agentes planejando (a busca é fatiada em ticks; a vanilla planeja tudo de uma vez). Andando contra um porco parado: 6–16% das sobreposições de quem anda, contra 1,4–13% na vanilla.

Decisão: nenhuma mudança de comportamento padrão para a sobreposição. Afastar agentes exigiria evitar entidades na direção, o que muda o movimento padrão e custa consultas de entidades por agente. Faz mais sentido como opção da etapa de grupos (espaçamento de formação opt-in), medida separadamente.

## Limitações

- Uma arena plana com obstáculos de bloco inteiro e porcos; outros corpos, terrenos e dimensões ficam para a etapa de benchmarks amplos.
- Sobreposição amostrada a cada 8 ticks; comparações da vanilla com uma repetição.
- Com mais de 2.000 agentes e limites padrão, parte dos contatos é de agentes esperando atendimento (sem rumo novo); os limites adaptativos do PR 5 reduzem essa espera.
