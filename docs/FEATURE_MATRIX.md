# Matriz de funcionalidades

| Capacidade | Referência examinada | Chunk Observatory 2.0 |
|---|---|---|
| Decisão e preempção | AzureCortex, GoalExecutor | Seleção por utilidade, margem de troca, árvores com sequência, seletor e condição, transições hierárquicas e ações interrompíveis. |
| Planejamento por pré-condições | AzureCortex, interface GoalPlanner | Busca incremental de menor custo para fatos booleanos e ações, com limites de estados e fronteira. |
| Memória | AzureCortex e SmartBrainLib | Blackboard tipado com expiração, evidências por entidade com idade, confiança, velocidade, previsão e NBT. |
| Sensores | SmartBrainLib, ExtendedSensor, e Midnight Lurker, procedimento de stalking | Visão direta e periférica, obstáculos, influência de luminosidade, sinal de passos, vibração e som aproximado. |
| Conhecimento do jogador | Chunk Activity Tracker, contadores públicos | Consulta de histórico regional, perfil recente por jogador, mapa de presença, trilha de chunks, hipótese de residência e agrupamento de território. |
| Conhecimento espacial local | MineColonies, cache de chunks já carregados | Consultas carregadas para entrada, vidro, cama, material construído e cobertura. |
| Grupos | The Hordes, referência funcional de encontros | Evidência compartilhada por dimensão e grupo, com expiração. Coordenação de papéis fica a cargo do consumidor. |
| Rotas | MineColonies; PathEngine e Travelers apenas no nível da publicação | A* incremental carregado para terra, ar e água. Rota assíncrona sobre grade imutável fornecida pelo consumidor. |
| Movimento | SmartBrainLib, classes Smooth; GeckoLib, AnimationController | Seguimento de pontos, desvio por células ocupadas, recálculo espaçado, vetor de órbita, aceleração limitada e impulso de dash. |
| Interação e encontros | The Fallen e Midnight Lurker | Política opcional de observação, investigação, emboscada e retirada. Helper de porta de madeira com política do consumidor e regra de mob griefing. |
| Desempenho | Lithium, navegação ativa | Orçamento e limite por tick, cadências perto/longe, despertar explícito e métricas agregadas. |

As referências da coluna central podem oferecer outras capacidades. A tabela registra as relações de projeto verificadas na leitura e as funções expostas pela versão entregue. Consulte o [mapa de código](SOURCE_CODE_MAP.md) e o [roadmap](ROADMAP.md).
