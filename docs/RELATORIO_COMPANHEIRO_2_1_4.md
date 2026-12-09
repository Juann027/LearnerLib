# Companheiro com interrupção e retomada

O comparativo foi executado em Minecraft 1.21.1, NeoForge 21.1.267 e Java 21. Cada biblioteca controlou um porco com a mesma capacidade de movimento e recebeu o mesmo roteiro. Os seis momentos verificados foram seguir, perder o alvo e investigar, interromper a investigação diante de perigo, voltar à última pista, encerrar a busca quando a pista expirou e seguir após reencontrar o alvo.

| Biblioteca | Ticks com decisão correta | Maior atraso de decisão (ticks) | Roteiros completos | Mediana das médias do adaptador (µs) | Mediana dos p95 do adaptador (µs) |
|---|---:|---:|---:|---:|---:|
| Chunk Observatory 2.1.4 | 4140/4140 | 0 | 12/12 | 1,90 | 2,38 |
| SmartBrainLib 1.16.11 | 4140/4140 | 0 | 12/12 | 3,07 | 3,67 |
| AzureCortex 0.1.7 | 4140/4140 | 0 | 12/12 | 3,87 | 5,26 |

O comparativo soma seis rodadas medidas por biblioteca em cada uma de duas JVMs, após uma rodada de aquecimento por biblioteca. O roteiro completo exige a interrupção da investigação, a chegada ao ponto de retirada, a chegada à última pista após retomar a busca e a chegada ao novo destino. Cada chegada exige distância inferior a 0,75 bloco. Os atrasos em ticks medem a mudança da decisão. A posição real do mob é verificada separadamente. [Dados do companheiro](COMPANHEIRO_2_1_4.csv).

## APIs usadas e condições do teste

O Observatory usa `Cognition.utility` com histerese zero. O SmartBrainLib usa `FirstApplicableBehaviour` com comportamentos duradouros e condições de início e interrupção. O AzureCortex usa `CortexRuntime`, `PrioritySelector` e uma ação de emergência que interrompe uma investigação ainda elegível. As prioridades e o roteiro são escolhas do ensaio. As três bibliotecas recebem os sinais pré-programados e usam a mesma memória de pista e o mesmo navegador vanilla. As durações do adaptador são diagnósticas para um mob e incluem a chamada ao ciclo de decisão e suas transições. O custo de adquirir a pista com sensores, o agendador de produção do Observatory e a integração integral do Brain do SmartBrainLib ficam fora desse recorte. [SmartBrainLib 1.16.11](https://modrinth.com/mod/smartbrainlib/version/O5EpeqI3) · [AzureCortex 0.1.7](https://www.curseforge.com/minecraft/mc-mods/azurecortex/files/9261821).

## Navegação do AzureCortex com o orçamento de fábrica

A arena terrestre anterior configurava busca incremental com quatro expansões por tick. Nesta repetição, um diretório de jogo novo gerou a configuração pública do AzureCortex 0.1.7 com busca incremental ligada e 300 expansões por tick. O script registrou os valores carregados. A chamada a `MoveToDestinationAction` manteve os parâmetros explícitos do ensaio, incluindo velocidade 1,2 e raio 1. A chegada precisa do comparativo continua exigindo distância inferior a 0,633 bloco do centro.

| Orçamento do AzureCortex | Chegadas precisas | Mediana do erro final em 15 tentativas |
|---|---:|---:|
| 4 expansões por tick | 0/15 | 2,18 blocos |
| 300 expansões por tick | 0/15 | 2,19 blocos |

O primeiro avanço ocorreu na mediana no tick 8 com quatro expansões e no tick 5 com 300. Na rota da aranha, a mediana do erro final foi de 2,09 e 1,50 blocos, respectivamente. Essa comparação mede o efeito do orçamento sobre a ação e o critério de chegada especificados. A decisão de um companheiro continua sendo um teste separado. [Arena com quatro expansões](NAV_2_1_4.csv) · [Arena com o valor de fábrica](NAV_AZURE_PADRAO_2_1_4.csv) · [Comandos para reprodução](BENCHMARK_PLAN.md).
