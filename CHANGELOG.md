# Changelog

Formato livre, mais recente primeiro. Versões anteriores à 2.2.0 estão descritas nos relatórios de `docs/` (`RELATORIO_2_1_*.md`, `TERRENO_2_1_6.md`, `ESCADAS_2_1_7.md`) e no [roadmap](docs/ROADMAP.md).

## 2.2.0-dev (candidato de desenvolvimento, não publicado)

Ramo `phase/2.2.0-adaptive-intelligence`, a partir de `ae2e0f1` (2.1.7). Compatível com a 2.1.7: nenhuma assinatura pública removida, formatos persistentes apenas estendidos com campos opcionais, mod ID e pacotes inalterados. Detalhes: [arquitetura](docs/LEARNERLIB_2_2_0_ARCHITECTURE.md), [validação](docs/LEARNERLIB_2_2_0_VALIDATION.md), [limitações](docs/LIMITATIONS.md), [handoff](docs/HANDOFF_2_2_0.md).

### Navegação (marco 2.1.8)

- Piso e espaço livre calculados pela geometria de colisão (`TerrainModel`): escadas em todas as orientações e formatos, incluindo cantos internos e externos; lajes; camadas de neve; tapetes; alçapões; portas e portões abertos. Cercas e muros continuam obstáculos.
- `NavigationProfile`: largura, altura, degrau, salto, queda segura e permissão de portas por agente. `NavigationProfile.of(mob)` é o padrão.
- Corpos de 1 a 2 blocos de largura usam nós de canto e passam por aberturas de duas colunas.
- Portas de madeira fechadas só são atravessadas com permissão explícita (`withDoors`). O driver as abre ao chegar.
- Quedas seguras configuráveis (até 16 blocos). Terreno descarregado encerra a busca com `UNLOADED`.
- Reparo local de rotas bloqueadas, recuo exponencial após falhas, causa da falha (`Movement.Failure`), diagnósticos e reutilização de rotas no grupo (`RouteShare`).
- O destino pedido é resolvido para o nó ocupável mais próximo, e o início para o nó compatível com os pés do mob (por exemplo, sobre o degrau de uma escada).
- Custos por célula (`penalty`), usados pela memória de perigo e de falhas.

### Cognição adaptativa (marco 2.2.0)

- `SpatialMemory`: memória esparsa e limitada de lugares, com tipo, fonte, confiança decadente, dimensão e persistência opcional.
- `Adaptation`: estatísticas decadentes de sucesso e falha com ajuste limitado de utilidade. `Tactics.learned` integra o ajuste à `Cognition.utility`.
- `Evidence.estimate`: fusão de evidências com distinção entre observação, previsão, inferência e informação compartilhada.
- `Tactics`: perseguição, investigação, recuo, patrulha, guarda, distância preferida, cobertura, flanco, retomada de objetivo, seleção de alvo e evitação de perigo lembrado.
- `Squad`: grupos opcionais com quadro limitado de avistamentos, reservas de posição, papéis e rotas compartilhadas.
- `Cognition.priority`: seletor reativo opcional. `Cognition.selector` mantém a semântica da 2.1.7.
- Perfis de configuração: `Settings.AMBIENT`, `STANDARD`, `COMPANION`, `TACTICAL` e `NPC`.

### Inteligência espacial e desempenho

- `SpatialProfile`: hotspots, corredores, construção, áreas abandonadas e candidatos a território.
- `Observatory.field(level)`: mapa de atividade decadente por chunk (`ActivityMap`), limitado e sem disco.
- Agendador: `engage(ticks)`, `Observatory.metrics()` (decisões, atrasos, histograma, ticks degradados) e degradação opcional de agentes distantes sob sobrecarga (`Observatory.degradation`, comando `/chunkobservatory degradation <true|false>`, desligada por padrão).
- Revalidação de rota com memo por passo (menos avaliações de terreno repetidas).

### Ensaios e ferramentas

- Suítes novas de servidor dedicado: geometria (`benchmarks/geometry.gradle`), validação (`validation.gradle`) e demonstração (`demo.gradle`). Verificação dos exemplos 2.2.0 em `examples/` (`AdaptiveSmoke`).
- `benchmarks/run-suite.sh` aceita `SERVER_PORT`, `KEEP_WORLD` e `GRADLE_ARGS`.
- Testes JUnit em `src/test` (`./gradlew test`).

### Mudanças de comportamento para consumidores existentes

- O driver terrestre aceita terrenos antes recusados (escadas em canto, neve, tapetes, alçapões inferiores, portas abertas em que o corpo cabe) e corpos largos em passagens de duas colunas. Nos percursos da 2.1.7, os resultados foram iguais ou melhores (ver validação).
- Agentes com `Settings.persistent()` passam a gravar as listas opcionais `places` e `adaptation` no anexo de memória, só quando não estão vazias.
