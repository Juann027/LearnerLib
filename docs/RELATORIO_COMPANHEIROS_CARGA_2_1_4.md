# Companheiros sob carga com percepção no mundo

Em um servidor dedicado Minecraft 1.21.1 com NeoForge 21.1.267 e Java 21, comparei Chunk Observatory 2.1.4, SmartBrainLib 1.16.11 e AzureCortex 0.1.7 com populações de 100 e 500 companheiros. Cada mob verifica a linha de visão real até o alvo. Uma parede bloqueia a visão e um bloco de magma representa um perigo temporário. Todos os agentes usam a mesma regra para lembrar a última posição visível e a mesma navegação vanilla.

Cada linha soma seis rodadas de 345 ticks para contar roteiros completos. As latências em ticks são as medianas dos p95 das seis rodadas. Os tempos em milissegundos usam as três rodadas da primeira JVM. A segunda execução repetiu os desfechos de comportamento, mas coincidiu com a compilação e o início do teste dedicado dos exemplos. Ambas estão no CSV. A reação é medida até a mudança de ação. A conclusão do roteiro também exige chegada física, medida a menos de 0,75 bloco de cada destino. O valor −1 indica que o p95 atingiu agentes que perderam a transição.

| Companheiros | Biblioteca | Roteiros completos | Perda de contato (ticks) | Perigo (ticks) | Retomada (ticks) | Reencontro (ticks) | Trabalho do adaptador (ms/tick) | Tick total (ms) |
|---:|---|---:|---:|---:|---:|---:|---:|---:|
| 100 | Observatory | 600/600 | 3 | 3 | 3 | 3 | 0,824 | 1,576 |
| 100 | SmartBrainLib | 600/600 | 3 | 3 | 3 | 3 | 0,876 | 1,844 |
| 100 | AzureCortex | 600/600 | 3 | 3 | 3 | 3 | 0,862 | 1,963 |
| 500 | Observatory | 3000/3000 | 3 | 3 | 3 | 3 | 3,656 | 11,834 |
| 500 | SmartBrainLib | 3000/3000 | 3 | 3 | 3 | 3 | 3,785 | 11,872 |
| 500 | AzureCortex | 3000/3000 | 3 | 3 | 3 | 3 | 3,807 | 11,484 |

| Companheiros | Biblioteca | Interromperam a investigação | Chegaram na retirada | Chegaram à pista | Chegaram ao alvo final | Ticks acumulados com colisão horizontal |
|---:|---|---:|---:|---:|---:|---:|
| 100 | Observatory | 600/600 | 600/600 | 600/600 | 600/600 | 0 |
| 100 | SmartBrainLib | 600/600 | 600/600 | 600/600 | 600/600 | 0 |
| 100 | AzureCortex | 600/600 | 600/600 | 600/600 | 600/600 | 0 |
| 500 | Observatory | 3000/3000 | 3000/3000 | 3000/3000 | 3000/3000 | 0 |
| 500 | SmartBrainLib | 3000/3000 | 3000/3000 | 3000/3000 | 3000/3000 | 0 |
| 500 | AzureCortex | 3000/3000 | 3000/3000 | 3000/3000 | 3000/3000 | 0 |

As três bibliotecas usam as APIs de decisão do teste de um companheiro. A arena chama os adaptadores na mesma cadência de quatro ticks e distribui os agentes em quatro fases. São três rodadas medidas depois do aquecimento por combinação, em ordem alternada, em cada uma de duas JVMs. O alvo é uma entidade do servidor e muda de posição nos momentos definidos pelo roteiro. A detecção de perigo é um sensor comum de bloco e distância. Os companheiros partem da mesma posição. A equipe da arena desativa empurrões entre companheiros para que o resultado reflita o roteiro individual sob carga.

O tempo de trabalho inclui a percepção comum, o adaptador de decisão e a emissão de rotas vanilla. O tempo do tick inclui também a simulação da arena. O ensaio compara os ciclos de decisão nesse ambiente e com essa cadência. Os agendadores de produção, sensores próprios e navegadores de cada biblioteca exigem um ensaio de integração separado. [CSV completo](COMPANHEIROS_CARGA_2_1_4.csv) · [Como reproduzir](BENCHMARK_PLAN.md) · [Comparativo com um companheiro](RELATORIO_COMPANHEIRO_2_1_4.md).

## Exemplos de integração

Seguimento, abrigo, patrulha, preempção da flag MOVE por um objetivo vanilla e remoção de agente passaram no servidor dedicado e em um mundo solo aberto no cliente NeoForge. [Código e reprodução](../examples/README.md).
