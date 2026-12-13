# Compartilhamento de rotas em squads (2.2.0)

`Squad.routeSharing(...)` escolhe como membros reaproveitam rotas (padrão inalterado: `EXACT_SHARED`).
Na integração ficaram só `INDEPENDENT` e `EXACT_SHARED`; o modo por trecho foi medido, rejeitado e removido
(decisão do Juan, 13/12/2026). O código do experimento continua no histórico do PR 7 (commits 2d5bc81 a 87fb6aa).

- `INDEPENDENT`: nenhuma rota compartilhada.
- `EXACT_SHARED` (padrão, comportamento anterior): rota que começa ao lado e termina no mesmo alvo.
- `TRUNK_SHARED` (removido): também aproveita o trecho do meio de uma rota que passa a até 3 blocos
  e termina a até 8 do alvo; o membro percorre o trecho e busca sozinho o resto. No máximo 2 membros entram na
  mesma rota. Todo waypoint reaproveitado é revalidado para o corpo que o recebe; se falhar, busca individual.

## Medido (Scale, converge, porcos, mesmo runner, 2 repetições)

| 500 agentes | metas | chegadas | buscas | tempo de IA |
|---|---|---|---|---|
| sem squad | 1020 | 1146 | 1667 | 0,648 ms |
| squad exato | 1009 (−1%) | 1137 | 1224 (−27%) | 0,663 ms (ruído) |
| squad trecho, limite 2 | 756 (−26%) | 831 (−27%) | 895 (−46%) | 0,893 ms (+38%) |

Run anterior sem o limite de 2 por rota: trecho com −33% de metas em 500 e −49% em 1000; exato com −8% de buscas
em 1000 e metas iguais.

## Conclusão

- O modo exato, já padrão para quem usa squads, economiza buscas sem perder metas.
- O modo trecho economiza buscas mas piora o comportamento (menos metas e chegadas, mais tempo de IA). O limite de
  2 membros por rota melhorou pouco; a causa do tempo de IA maior não foi isolada. Removido antes da integração.
