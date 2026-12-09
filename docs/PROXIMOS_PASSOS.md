# Próximos passos após a 2.1.2

1. **Reagir a eventos urgentes sob carga.** Medir o tempo entre um sinal de perigo e a primeira ação do mob. Com 1.000 mobs, o p99 do intervalo entre decisões foi de 27 ticks. A meta inicial proposta é reduzi-lo a 15 ticks no mesmo ensaio, preservando o orçamento e conferindo que todos os agentes continuam recebendo decisões.
2. **Melhorar os desvios terrestres.** Medir o tempo até o primeiro movimento e a recuperação quando surge uma parede. No perfil padrão, a parede inserida custou 118 ticks contra 110 do vanilla. Buscar 110 ticks ou menos mantendo as 15 chegadas em 15 tentativas e reduzindo as colisões.
3. **Comparar um comportamento completo.** Fazer um companheiro seguir o jogador, perder contato, investigar a última pista, interromper a busca diante de perigo e retomá-la. Executar o mesmo roteiro com Observatory, SmartBrainLib e AzureCortex, usando sinais, cadências e tolerâncias iguais. Publicar acertos, latência e custo por tarefa concluída.
4. **Facilitar a adoção por outros mods.** Entregar exemplos executáveis de um animal que busca abrigo e um NPC que patrulha, ao lado do companheiro usado no comparativo. Validar a troca de controle com a IA vanilla em servidor dedicado e em jogo solo.

Em cada etapa de implementação, repetir os testes de compatibilidade da API e dos mundos e as travessias terrestres, aquáticas e aéreas da 2.1.2. Os números acima são metas propostas para orientar o desenvolvimento. [Resultados de referência](RELATORIO_2_1_2.md).

## Andamento na 2.1.3

O despertar prioritário e o perfil opcional para decisões frequentes à distância foram implementados na primeira etapa. A segunda já tem uma medida de tempo entre o aparecimento da parede e o deslocamento lateral observável. A próxima alteração terrestre deve reduzir esse intervalo e os ticks de colisão, preservando a chegada. [Resultados da 2.1.3](RELATORIO_2_1_3.md).

## Andamento na 2.1.4

A segunda etapa acrescentou replanejamento no mesmo atendimento em que o driver detecta um trecho bloqueado e antecipou a inspeção de pontos logo após um atalho. O ensaio agora verifica paredes inseridas em dois momentos distintos. O próximo passo do roadmap é comparar o comportamento completo de companheiro. [Resultados da navegação](RELATORIO_2_1_4.md).

## Comparação do companheiro na 2.1.4

A terceira etapa já tem um ensaio em servidor dedicado com perda de contato, interrupção, retomada, expiração da pista e chegada física para as três bibliotecas. A próxima validação aumenta a população e substitui as entradas pré-programadas por percepção no mundo para medir a latência completa. [Resultados do companheiro](RELATORIO_COMPANHEIRO_2_1_4.md).

## Percepção sob carga e exemplos de integração

O ensaio de percepção no mundo foi executado em lotes de 100 e 500 agentes, com a mesma cadência e o mesmo navegador vanilla. Os exemplos do companheiro, do animal e do vigia exercitam a API da biblioteca e a alternância da flag MOVE com um objetivo vanilla. A arena dos exemplos passou no servidor dedicado e no servidor integrado do cliente NeoForge 1.21.1. [Relatório sob carga](RELATORIO_COMPANHEIROS_CARGA_2_1_4.md) · [Guia dos exemplos](../examples/README.md).

## Visão nativa entre mobs na 2.1.5

A seleção de entidades por classe e predicado já passa pelo sensor nativo. O próximo ensaio de navegação compara o driver e o vanilla em lajes, escadas e portas, registrando chegada, colisão e tempo por direção. Para percepção, a próxima condição de estresse é aumentar a quantidade de alvos possíveis de cada observador e medir a fila e as alocações. [Relatório da visão](VISAO_2_1_5.md).

## Terreno na 2.1.6

A travessia de laje inferior seca já tem correção e ensaio nos dois sentidos. A escada reta tem uma falha reproduzida e um resultado vanilla de referência. O ensaio de portas deve usar um mob que caiba entre o batente e a folha aberta para estudar a geometria e o deslocamento lateral. [Pista de terreno](TERRENO_2_1_6.md)

## Escadas retas na 2.1.7

O driver atravessa um degrau ou três degraus em sequência. A próxima pista de portas precisa de um mob que caiba na passagem com a folha aberta. Comparar porta aberta e fechada nos dois sentidos, com a chegada física e as colisões como critérios. [Pista de escadas](ESCADAS_2_1_7.md)
