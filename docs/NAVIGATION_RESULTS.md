# Navegação terrestre em servidor dedicado

Minecraft 1.21.1, NeoForge 21.1.267, Java 21. Cada tentativa recebe um mob com objetivos vanilla removidos, um destino a 17 blocos e multiplicador de velocidade 1,2. O mundo plano tem uma plataforma compartilhada pelos três casos. O ensaio mantém dois chunks da arena ativos. São três repetições por cenário em ordem rotacionada, com um limite de 360 ticks por tentativa e taxa configurada de 100 TPS. Os valores abaixo são tempos de simulação em ticks.

| Cenário | Vanilla | Chunk Observatory 2.1.0 | Chunk Observatory 2.1.1 | AzureCortex 0.1.7 | Erro final mediano do AzureCortex |
|---|---:|---:|---:|---:|---:|
| Reta | 106 ticks | 108 ticks | 92 ticks | 0/3 chegadas | 2,05 blocos |
| Parede estática | 121 ticks | 157 ticks | 134 ticks | 0/3 chegadas | 2,25 blocos |
| Degrau de um bloco | 116 ticks | 121 ticks | 105 ticks | 0/3 chegadas | 2,18 blocos |
| Parede colocada após início | 121 ticks | 155 ticks | 133 ticks | 0/3 chegadas | 2,25 blocos |
| Aranha contorna parede | 91 ticks | 180 ticks | 157 ticks | 0/3 chegadas | 2,09 blocos |

A chegada precisa exige distância ao centro do destino inferior a aproximadamente 0,632 bloco. O vanilla usa o navegador do mob. O Chunk Observatory executa a busca e o driver pelo agendador, com intervalo de um tick no ensaio. O AzureCortex usa sua ação pública `MoveToDestinationAction` com busca incremental, quatro nós por passo, raio configurado de um bloco e navegação vanilla na aplicação do último waypoint que encontrou. A diferença observada no AzureCortex mede a precisão de chegada dessa ação e configuração. Ela não caracteriza todas as APIs da biblioteca. [AzureCortex 0.1.7 analisado](https://www.curseforge.com/minecraft/mc-mods/azurecortex/files/9261821).

A correção 2.1.1 comanda o próximo waypoint no callback que conclui o anterior. A comparação com a 2.1.0 usa a mesma arena e configuração dos navegadores em execuções distintas. O ensaio mede uma entidade por vez e o tempo de início inclui a inicialização da entidade no mundo. MSPT e tempo no adaptador estão no CSV para diagnóstico. A instrumentação do adaptador cobre a chamada pública de cada engine e tem escopo diferente em cada caso. Comparação de CPU sob carga, decisão geral, navegação aquática e voo físico seguem como ensaios próprios.

[CSV da 2.1.1](NAVIGATION_RESULTS.csv) · [CSV da 2.1.0](NAVIGATION_2_1_BASELINE.csv) · [Como reproduzir](BENCHMARK_PLAN.md#ensaio-comparativo-de-navegação-terrestre)
