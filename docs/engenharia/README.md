# Engenharia de desempenho do LearnerLib

Programa de engenharia iniciado em 12/12/2026 sobre o LearnerLib 2.1.7 e continuado sobre a 2.2.0-dev (mod `chunkobservatory`,
Minecraft 1.21.1, NeoForge 21.1.267, Java 21). Cada documento separa o que foi **medido** (com
comando, commit e ambiente), o que foi **estimado** e o que é **teórico**.

| Documento | Conteúdo |
|---|---|
| [ESTADO_E_AMBIENTE.md](ESTADO_E_AMBIENTE.md) | Situação da 2.2.0, investigação do 403, o que roda em cada ambiente |
| [ARQUITETURA.md](ARQUITETURA.md) | Mapa da 2.1.7: agendador, cognição, movimento, busca de rotas, visão e memória (a 2.2.0 está em `docs/LEARNERLIB_2_2_0_ARCHITECTURE.md`) |
| [METODOLOGIA.md](METODOLOGIA.md) | Infraestrutura de benchmark, métricas, estatística e comparação pareada |
| [LINHA_DE_BASE_2_1_7.md](LINHA_DE_BASE_2_1_7.md) | Números verificados da 2.1.7 no CI |
| [RESULTADOS_NAVEGACAO.md](RESULTADOS_NAVEGACAO.md) | Otimizações medidas sobre a 2.1.7, decisões e perfil |
| [RESULTADOS_2_2_0.md](RESULTADOS_2_2_0.md) | A 2.2.0 contra a 2.1.7 e as otimizações portadas para a 2.2.0 |
| [RESULTADOS_GRUPOS_E_CHUNKS.md](RESULTADOS_GRUPOS_E_CHUNKS.md) | Contatos com paredes, custo das buscas em grupo e leitura de chunks por tick |
| [RESULTADOS_COLISOES.md](RESULTADOS_COLISOES.md) | Contatos com parede, quinas nas curvas e sobreposição entre agentes |
| [RESULTADOS_BENCHMARKS_AMPLOS.md](RESULTADOS_BENCHMARKS_AMPLOS.md) | Outros corpos e terrenos, água, tempo-limite de waypoint e matriz final do PR 6 |
| [BASELINE_2_2_0_CONSOLIDADA.md](BASELINE_2_2_0_CONSOLIDADA.md) | A 2.2.0 com os PRs 2 e 3 integrados: comparação com a original e escala até 4000 agentes |
| [RESULTADOS_SCHEDULER_ESCALA.md](RESULTADOS_SCHEDULER_ESCALA.md) | Limite de agentes configurável, limites por tick, limites adaptativos opt-in e escala até 8192 |
| [RESULTADOS_SQUAD_ROTAS.md](RESULTADOS_SQUAD_ROTAS.md) | Modos de compartilhamento de rotas em squad; o modo por trecho foi medido e rejeitado |
| [RESULTADOS_2_4_0.md](RESULTADOS_2_4_0.md) | Interação com o terreno, stalking e NPC de exemplo: arena, suítes, compatibilidade e custo desligado |

## Checkpoint da 2.2.0 consolidada

O ramo `phase/2.2.0-adaptive-intelligence` reúne os PRs 2 a 7 (navegação, chunks por tick, TerrainModel,
scheduler, colisões, benchmarks amplos e squads). O ramo `checkpoint/2.2.0-consolidada` (commit b57cce0, sem novos commits) marca esse ponto; não é
uma release nem muda a versão. Padrões preservados: scheduler adaptativo desligado, limite de 4096 agentes,
squads com `EXACT_SHARED`, flutuação só para mobs cuja navegação flutua. `main` continua na 2.1.7.

Os resultados brutos de cada execução ficam nos logs e artefatos do workflow `CI` e do workflow
`Compare` no GitHub Actions. As tabelas destes documentos citam o run de origem.
