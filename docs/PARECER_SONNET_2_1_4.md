# Segunda leitura da avaliação do Sonnet sobre a 2.1.4

A crítica mais importante para autores de mods é a visão nativa restrita a jogadores. O histórico espacial persistente e o agendador já atendem casos de uso distintos, mas um lobo que procure uma ovelha ainda exige percepção implementada pelo consumidor. A análise foi conferida no código e nos resultados arquivados. Nenhum benchmark novo foi executado para este parecer.

| Ponto levantado | O que a 2.1.4 permite afirmar |
|---|---|
| Visão de outros mobs | Em ObservatoryRuntime.scanVision e observeVisible os candidatos são ServerPlayer. O teste com companheiros usa um sensor do próprio ensaio para enxergar um porco. |
| Comportamentos prontos | Há exemplos executáveis de seguimento, abrigo e patrulha, com arbitragem de movimento via Goal vanilla, validados em servidor dedicado e solo. Eles ajudam na adoção. Um catálogo público com suporte contínuo e interrupção de ações cognitivas ainda é trabalho em aberto. |
| Planejamento e movimento | Goap.Search avança por fatias e devolve passos. Cabe ao consumidor executá-los e reagir a falhas. Movement.Driver rejeita largura acima de 2,98, altura acima de 4 e novos destinos a distância de 56 blocos ou mais. O limite de 384 estados se aplica à busca do driver. |
| Memória e alocações | Os limites de capacidade restringem crescimento nas estruturas indicadas. Para avaliar retenção ao longo do tempo é preciso medir ciclos de criação, remoção e descarregamento. RouteSearch.best usa HashMap<BlockPos, Integer>. Uma troca por chaves primitivas merece medição de alocações e regressão de rotas antes de entrar na lib. |
| Comparação de ecossistemas | O pacote avaliado tem como alvo NeoForge 1.21.1. A abrangência de loaders dos concorrentes varia por versão. Este parecer não verificou toda a oferta do ecossistema nem a exclusividade do histórico regional. |

## O que os ensaios permitem comparar

Os 2,037 ms médios e 2,952 ms no p99 com mil mobs vêm da perseguição da versão 2.1. Houve trabalho pendente em 132 de 200 ticks. O limite de 2 ms se aplica de forma cooperativa e o callback em curso pode excedê-lo. [Ensaio de perseguição](CHASE_RESULTS.md)

No ensaio da 2.1.4 com 500 companheiros, cada biblioteca completou 3.000 de 3.000 roteiros. O Observatory teve o menor p95 de tempo no adaptador (3,656 ms). O AzureCortex teve o menor p95 do tick inteiro (11,484 ms, frente a 11,834 do Observatory e 11,872 da SmartBrainLib). Os tempos são medianas de três p95 de uma JVM. A segunda JVM confirmou os desfechos. A arena igualou percepção, cadência e navegação vanilla e desativou empurrões entre companheiros. A diferença pequena observada não estabelece vantagem geral sob carga. [Protocolo e resultados](RELATORIO_COMPANHEIROS_CARGA_2_1_4.md)

## Prioridade proposta

Adicionar visão opcional de LivingEntity filtrada pelo consumidor, preservando o caminho atual para jogadores. Limitar candidatos examinados e testes de linha de visão, com alternância para evitar que candidatos válidos fiquem permanentemente sem avaliação. Validar com predadores, presas e entidades neutras em campo aberto e atrás de uma parede. Medir avistamentos corretos, tempo de detecção no p95 e p99, ticks com fila pendente e custo total do tick com 100 e 500 agentes. Rodar o cenário atual de jogadores como controle de regressão. Depois, avaliar o executor GOAP com interrupção e falha de passos. A ampliação de loaders é uma decisão separada de adoção e manutenção.
