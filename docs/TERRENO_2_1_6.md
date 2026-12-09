# Navegação terrestre em lajes na 2.1.6

O driver terrestre representa a superfície de lajes inferiores secas a meio bloco de altura para mobs de até 0,98 bloco de largura. Testa o espaço necessário acima da laje e usa a altura da superfície para seguir cada ponto. Atalhos que exigem trajeto plano continuam dependendo de piso plano. A laje alagada continua sujeita às regras de terreno com fluido.

## Pista de terreno

A mesma pista em corredor mede três repetições por sentido do percurso com o navegador vanilla e com o driver do Observatory em cadência de um tick. Cada repetição usa um novo porco, o mesmo piso, velocidade configurada em 1,2, destino a 17 blocos e limite de 360 ticks. A chegada exige distância inferior a aproximadamente 0,632 bloco da posição de destino. O teste de paredes dinâmicas e o de mobilidade usam o perfil padrão do Observatory. O tempo em ticks descreve a simulação. Os tempos de CPU se aplicam ao ambiente de teste.

| Terreno | Vanilla | Observatory 2.1.5 | Observatory 2.1.6 |
|---|---:|---:|---:|
| Laje inferior seca | 6/6 | 0/6 | 6/6 |
| Laje superior | 6/6 | 6/6 | 6/6 |
| Escada reta | 6/6 | 0/6 | 0/6 |
| Porta aberta | 0/6 | 0/6 | 0/6 |
| Porta fechada | 0/6 | 0/6 | 0/6 |

A travessia da laje inferior seca levou 89 ticks no Observatory e 88 no vanilla em cada direção, com zero ticks de colisão horizontal. A porta aberta em um corredor de um bloco tem uma folha que ocupa parte da largura. O porco usado no ensaio colidiu no vanilla e nenhum navegador atravessou. Um mob mais estreito é necessário para avaliar uma passagem aberta fisicamente disponível. As escadas retas continuam sendo uma lacuna demonstrada pelo teste.

O modo `terrain` testa a tabela acima. O modo `slab-safety` verifica também o destino sobre uma laje seca e a rejeição de uma laje alagada. Em um mundo plano descartável, execute `OBS_NAV_SUITE=terrain ./gradlew -I benchmarks/navigation.gradle runServer` no NeoForge 21.1.267 com Java 21. As suítes `dynamic`, `mobility` e `azure-default` verificam os cenários existentes. [Resultados por tentativa](TERRENO_2_1_6.csv)

## Verificações adicionais

- O driver chegou à posição sobre a laje seca ou partiu dela com sucesso em 6/6 tentativas. Recusou o ramo com laje alagada nas seis tentativas.
- Nas 6/6 tentativas com paredes dinâmicas, o driver atingiu o destino. Com a parede colocada no tick 12, o desvio lateral levou 9 ticks no Observatory e 23 no vanilla. Com inserção no tick 28, levou 6 e 23 ticks, respectivamente.
- Voo e natação com movimento físico terminaram em 6/6 no Observatory. A suíte terrestre com AzureCortex 0.1.7 em configuração padrão também passou em todos os 30 trajetos do Observatory, somando os dois perfis testados.
- O build com `trackerTest` passou. A auditoria conferiu 37 tipos públicos da 2.1.5 e um ciclo de leitura e gravação de regiões entre as duas versões. [Compatibilidade](COMPATIBILIDADE_2_1_6.txt)

## Repetição do controle de desempenho da 2.1.5

O controle comparou 2.1.4 e 2.1.5 com mil mobs, dois clientes de protocolo, mundos planos novos com semente 215012 e a suíte de reação. Cada versão roda em uma JVM separada e usa o mesmo orçamento padrão. Os pares da tabela seguem a ordem real de execução. Cada versão atendeu 192 de 192 alertas em cada par. Uma tentativa da 2.1.4 parou antes da coleta porque o despertar interno excedeu o prazo da checagem funcional. O terceiro par usa uma nova execução desse cenário.

| Ordem | p95 do tick 2.1.4 → 2.1.5 | p99 de reação 2.1.4 → 2.1.5 | p99 do intervalo entre decisões 2.1.4 → 2.1.5 |
|---|---:|---:|---:|
| 2.1.4, 2.1.5 (par anterior) | 52,65 → 61,38 ms | 1 → 2 ticks | 26 → 26 ticks |
| 2.1.5, 2.1.4 | 61,51 → 54,01 ms | 0 → 4 ticks | 26 → 41 ticks |
| 2.1.4, 2.1.5 | 53,77 → 59,26 ms | 4 → 0 ticks | 27 → 26 ticks |

As diferenças de reação e de CPU mudaram de sentido entre pares. Em todos houve fila em 199 ticks da janela medida. O ensaio também registra o custo de simulação do servidor, e a variação observada limita a atribuição de uma diferença ao sensor. O caso de intervalo de 41 ticks merece medição com mais rodadas e perfil de CPU. Estes pares mediram as versões 2.1.4 e 2.1.5. [Amostras](CONTROLE_JOGADORES_PAREADO_2_1_6.csv)
