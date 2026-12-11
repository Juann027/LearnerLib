# Auditoria de base para o ciclo 2.2.0

Checkpoint 1 do ciclo 2.2.0. Registra o estado real do repositório antes de qualquer alteração, a reprodução do build e dos ensaios e as divergências encontradas entre a documentação e o código.

## Estado remoto verificado

| Item | Valor |
|---|---|
| Repositório | `https://github.com/Juann027/LearnerLib` |
| Ramo de base | `main` |
| Commit de base | `ae2e0f1a3bed98c9b967a08d5f3e2d78938201b0` (`Adiciona pacote completo do LearnerLib 2.1.7`), precedido por `f68c50b` |
| Ramo de trabalho | `phase/2.2.0-adaptive-intelligence` |
| Versão declarada | 2.1.7, mod ID `chunkobservatory`, pacote público `dev.chunkobservatory.api` |
| Plataforma | Minecraft 1.21.1, NeoForge 21.1.267, Java 21, Gradle 8.14 (wrapper), ModDevGradle 2.0.148 |

## Layout das fontes

O código-fonte completo está versionado diretamente no repositório (`src/main`, `src/trackerTest`, `benchmarks/`, `examples/`). Não foi necessário extrair fontes de pacote. O arquivo `dist/learnerlib-2.1.7-completo.zip` contém a mesma árvore e o JAR publicado; a comparação por `diff -r` não encontrou diferenças nas fontes. O JAR recompilado a partir do commit de base tem classes byte a byte idênticas às do JAR distribuído (SHA-256 do JAR distribuído: `4fce87f22d3fa1acf715adb5299221199b642b8ec421c34d6fe3a0316c2d7810`; o JAR recompilado difere apenas nos metadados do ZIP).

| Fonte | Linhas | Conteúdo |
|---|---:|---|
| `src/main/java/dev/chunkobservatory` | 1.572 | Entrada do mod, runtime do agendador, rastreador, armazenamento regional, perfis recentes, attachments |
| `src/main/java/dev/chunkobservatory/api` | 1.523 | API pública (10 arquivos, 37 tipos públicos) |
| `src/trackerTest` | 437 | Testes executados por `check` |
| `benchmarks/` | 1.762 | Seis harnesses de servidor dedicado e o verificador de compatibilidade |

## API pública

A lista completa de assinaturas de 2.1.7 está em [API_SIGNATURES_2_1_7.txt](API_SIGNATURES_2_1_7.txt) (gerada com `javap -public` sobre o JAR de base). São 37 tipos públicos. `benchmarks/compat.py` verifica que todas as assinaturas antigas continuam presentes em um JAR novo.

## Formatos persistentes

| Dado | Local | Formato |
|---|---|---|
| Histórico de atividade por chunk e jogador | `<mundo>/chunk_observatory/<dimensão em hex>/r.<x>.<z>.bin` | Binário v1: magic `COBS` (`0x434F4253`), versão 1, contagem de chunks, por chunk o slot e os jogadores com UUID e três `long` (ticks, colocados, quebrados). Escrita atômica com arquivo temporário e `fsync`. |
| Memória sensorial da entidade | Attachment NeoForge `chunkobservatory:memory` do mob | NBT: `program`, `dimension`, lista `observations` (`subject`, `sense`, `pX..vZ`, `tick`, `ttl`, `certainty`). |
| Perfil recente do jogador | Attachment `chunkobservatory:profile` do jogador, copiado na morte | NBT: lista `cells` (dimensão, chunk, `seen`, `ticks`, `arrivals`, `placed`, `broken`, `longVisits`, `lastLongVisit`, `lastSleep`) e lista `route`. |

## Propriedade de threads

- Thread do servidor: `ObservatoryRuntime` (agentes, filas, sinais, grupos), `ActivityTracker` (visitas e mudanças pendentes), `RecentActivity`, `Movement.Driver` e a busca A* do driver, que roda incrementalmente no tick.
- `chunk-observatory-io` (uma thread): todo acesso a disco, `failedWrites` e `regionCache`.
- `chunk-observatory-path` (uma thread, fila de 16): somente `Observatory.path`, sobre `RouteSearch.Grid` imutável.

## Limitações de navegação confirmadas no código de 2.1.7

1. O piso é decidido por tipo de bloco: bloco com face superior sólida, laje inferior seca ou escada reta inferior seca, as duas últimas só para largura até 0,98.
2. Qualquer bloco com forma de colisão não vazia no volume do corpo bloqueia a célula. Tapetes, camadas de neve com colisão, alçapões inferiores e sensores de luz são obstáculos; portas abertas nunca são atravessáveis, mesmo por um corpo estreito.
3. Escadas em canto (internas e externas) e escadas invertidas não são piso. Escadas retas só podem ser atravessadas ao longo do próprio eixo.
4. Descidas aceitam apenas um bloco por transição.
5. Mobs de 1 a 2,98 blocos de largura usam uma área de 3 × 3 colunas centrada na célula e precisam de piso inteiro em todas, o que impede passagens de dois blocos.
6. Não há abertura de portas pelo driver. O replanejamento usa intervalo fixo de 20 ticks e não informa a causa de uma falha. Uma rota invalidada é sempre refeita do início.

## Reprodução de build e testes

`./gradlew build` em contêiner Linux com 4 vCPUs e OpenJDK 21.0.13: `BUILD SUCCESSFUL` em 2 min 33 s a frio. `trackerTest` imprimiu as três linhas `OK` esperadas.

## Reprodução dos ensaios de navegação

Os ensaios foram executados com `benchmarks/run-suite.sh` em servidor dedicado, mundo plano novo por suíte e semente 215012, a partir de uma worktree do commit de base. Os resultados brutos estão em `benchmarks/results/2.2.0/baseline-2.1.7/`.

| Suíte | Resultado de 2.1.7 reproduzido |
|---|---|
| `stairs` | 12/12 para vanilla e para o Observatory, zero colisões no Observatory; ticks idênticos ao CSV publicado (88, 91, 90, 96). |
| `terrain` | Lajes e escadas 6/6 por percurso; portas aberta e fechada 0/6 nos dois navegadores, como publicado. |
| `slab-safety` | Destino em laje 6/6; laje alagada recusada 6/6 pelo Observatory. |
| `dynamic` | 6/6; reação lateral mediana de 9 ticks (`NEW_WALL`) e 6 ticks (`LATE_WALL`). |
| `mobility` | Voo e natação 6/6. |

A simulação é determinística nesses ensaios: os ticks por tentativa repetem exatamente. As colunas de MSPT variam entre execuções.

## Divergências entre documentação e código

- O README descreve "A* incremental e assíncrono". O A* do driver roda incrementalmente na thread do servidor; só `Observatory.path` usa o worker assíncrono.
- `PERFORMANCE_ANALYSIS.md` afirma que o driver reduz a fatia de busca para mobs largos. O código usa as mesmas fatias (12 ou 4) para qualquer largura.

## Gargalos conhecidos antes das mudanças

- Visão: até dois raycasts por decisão de agente próximo; listas de jogadores por decisão.
- Busca do driver: `HashMap<BlockPos,Integer>` e `PriorityQueue` de registros, com alocação por nó.
- Perseguição com 1.000 agentes: 2,037 ms/tick de IA em média no ensaio histórico, com 132 ticks com fila pendente.

## Licenças e dependências

O mod declara licença `Unspecified`. GeckoLib 4.9.6 (MIT) é `compileOnly` e opcional. AzureCortex 0.1.7 (MIT) e SmartBrainLib 1.16.11 (MPL 2.0) entram apenas nos classpaths dos ensaios, por init scripts, e são excluídos do JAR. A auditoria de licenças anterior está em [LICENSE_AUDIT.md](LICENSE_AUDIT.md).
