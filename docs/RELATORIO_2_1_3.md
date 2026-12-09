# Chunk Observatory 2.1.3 — reação a eventos sob carga

A primeira etapa do roadmap mediu o tempo entre um evento dirigido a um agente e a ação de interromper sua rota. O agendador da 2.1.3 intercala os pedidos explícitos de despertar com trabalho normal e reduz as fatias de busca e a frequência do movimento quando o tick anterior deixou trabalho vencido. A configuração continua em 2 ms e 256 atendimentos por tick. O orçamento de tempo é verificado entre callbacks.

## Comparação com 1.000 mobs

A tabela mostra a mediana de três execuções por perfil. Cada execução usa dois clientes, 120 ticks de aquecimento, 200 ticks medidos e 192 alertas divididos em seis lotes. O p99 é calculado dentro de cada execução. As três rodadas consideradas para a 2.1.3 padrão usam a mesma implementação final. Há uma repetição adicional para diagnóstico por distância. A primeira rodada da 2.1.2 coincidiu parcialmente com compilação na máquina. As linhas individuais e os controles sem agentes estão nos CSVs.

| Perfil | Alerta até ação p99 (ticks) | Intervalo entre decisões p99 (ticks) | IA média (ms/tick) | IA p99 (ms/tick) | Tick do servidor p99 (ms) | Ticks com fila vencida / 200 |
|---|---:|---:|---:|---:|---:|---:|
| 2.1.2 padrão | 8 | 27 | 2,1031 | 2,2522 | 44,3809 | 199 |
| 2.1.3 padrão | 0 | 27 | 2,0957 | 3,2275 | 39,8781 | 199 |
| 2.1.3 responsivo | 0 | 13 | 2,1092 | 4,1434 | 39,9261 | 199 |

Todos os 576 alertas de cada perfil receberam a ação. Nos três servidores com a 2.1.2, o p99 de reação variou de 8–10 ticks. Na 2.1.3 padrão foi de 0–0. Um atraso de zero significa que o programa recebeu o alerta e mandou parar a rota no mesmo tick do servidor. O ensaio mede uma entrega dirigida pelo mod consumidor via wake(). A descoberta de perigo por visão ou som e o tempo até um cliente enxergar a parada são outras medidas. Todos os 1.000 agentes decidiram pelo menos uma vez incluindo o aquecimento. Em perseguição sob pressão, os callbacks em que o programa encontrou a rota no estado MOVING tiveram mediana 19101 na base e 13906 na nova versão padrão. Essa contagem depende da cadência e não mede distância percorrida ou chegadas únicas. Uma comparação de qualidade de perseguição com mil agentes ainda precisa medir esses desfechos. [Alertas](ALERTAS_2_1_3.csv) · [Custo e controles](CARGA_ALERTAS_2_1_3.csv).

### Por que o tempo entre decisões pode superar 15 ticks

Na execução instrumentada com o perfil padrão, os intervalos iniciados perto de jogadores tiveram p99 de 9 ticks em 34487 amostras. Para os iniciados longe, foram 28 ticks em 869 amostras. O perfil padrão marca a próxima decisão distante para 24 ticks depois. O diagnóstico usa a posição na decisão anterior e uma execução separada por causa do custo de instrumentação. [Dados por distância](DISTANCIA_2_1_3.csv).

O perfil opcional Observatory.Settings.RESPONSIVE reduz o intervalo distante para 10 ticks e mantém o próximo em 4. O p99 geral das três rodadas desse perfil variou de 13–13 ticks, frente à meta proposta de 15. A política de despertar funciona nos dois perfis. O p99 do tempo de IA do perfil responsivo variou de 2,0292–10,4637 ms/tick entre execuções. A frequência maior tem um custo que deve ser medido com o programa e a população do mod consumidor. Para reproduzir a carga histórica, sem os alertas dirigidos, foi executada também a arena com seis populações. A 1.000 mobs, o p99 entre decisões foi de 26 ticks com a 2.1.3 padrão e de 27 na medição arquivada da 2.1.2. Ambas as execuções da arena utilizam memória sem persistência. [Arena histórica repetida](CARGA_2_1_3.csv). Na repetição dessa arena com o perfil responsivo, o p99 a 1.000 mobs foi de 12 ticks, com IA média de 2.0082 ms/tick e trabalho vencido em 199 ticks dos 200. [Dados da arena com o perfil responsivo](CARGA_RESPONSIVA_2_1_3.csv).

## Regressões e próximo desvio a investigar

- Sob o limite de uma vaga por tick, três agentes com pedidos repetidos receberam duas decisões cada em seis ticks. Outra prova manteve decisões comuns em andamento diante de pedidos contínuos de despertar e verificou a remoção de um agente com pedido pendente.
- No solo, a lib completou 30 de 30 percursos entre dois perfis. A abelha e o bacalhau completaram todas as seis tentativas da lib. [Percursos terrestres](NAV_2_1_3.csv) · [Percursos físicos em água e ar](VOO_AGUA_2_1_3.csv).
- Na parede inserida, o primeiro deslocamento lateral de 0,25 bloco ocorreu em 25 ticks no perfil padrão e 23 no vanilla. A chegada levou 118 e 110 ticks, respectivamente. Os ticks com colisão foram 9 e 5. Essa medição orienta a próxima etapa de ajuste do desvio.
- A compilação, os testes da biblioteca e a comparação de assinaturas públicas e arquivos de região passaram. [Compatibilidade](COMPATIBILIDADE_2_1_3.txt) · [Método de reprodução](BENCHMARK_PLAN.md) · [API](API.md).

O comportamento completo de companheiro em três bibliotecas e a integração em cliente gráfico continuam no roadmap. A nova versão prioriza a entrega de eventos urgentes. Há fila vencida sob saturação e a navegação continua disputando tempo com a percepção.
