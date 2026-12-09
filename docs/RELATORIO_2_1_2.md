# Chunk Observatory 2.1.2

## Parecer técnico

A biblioteca completou 30 de 30 percursos terrestres somando dois perfis de agendamento. Também completou três voos com abelhas e três travessias com bacalhaus. O ganho mais expressivo no chão foi recuperar a navegação com percepção e decisão espaçadas. Uma rota ativa agora pode avançar a cada tick disponível, inclusive quando não há jogadores por perto.

### Rotas terrestres

As células com um número mostram a mediana de ticks até a chegada nas três repetições. O perfil padrão usa decisões a cada 4 ou 24 ticks. A arena terrestre não tem jogador próximo. O perfil de intervalo 1 decide todo tick. A comparação da 2.1.1 usa uma compilação dos fontes da entrega anterior com o protocolo desta versão.

| Percurso | 2.1.1 intervalo 1 | 2.1.1 padrão | 2.1.2 intervalo 1 | 2.1.2 padrão | Vanilla | AzureCortex 0.1.7 |
|---|---:|---:|---:|---:|---:|---:|
| Porco, reta | 92 | 0/3 chegadas | 88 | 90 | 87 | 0/3 chegadas |
| Porco, parede | 134 | 0/3 chegadas | 107 | 108 | 103 | 0/3 chegadas |
| Porco, degrau | 105 | 0/3 chegadas | 98 | 100 | 96 | 0/3 chegadas |
| Porco, parede inserida | 133 | 0/3 chegadas | 117 | 118 | 110 | 0/3 chegadas |
| Aranha, parede | 157 | 0/3 chegadas | 74 | 74 | 70 | 0/3 chegadas |

As quatro entradas usam os mesmos spawns, geometria, velocidade e chegada a menos de 0,633 bloco. O vanilla pode repetir imediatamente um primeiro pedido de rota recusado e os mobs terrestres são colocados sobre o piso com o estado de apoio correto. Na medição histórica, o vanilla podia esperar 20 ticks após uma recusa. Os valores publicados na 2.1.1 permanecem como histórico. Na aranha, o caminho do perfil padrão desta versão mede 18.58 blocos, contra 18.71 do vanilla. O custo de decidir e começar a andar também entra no tempo final. No perfil padrão houve 7 ticks de colisão na parede estática e 9 na parede inserida, contra 6 e 5 no vanilla. A aranha teve zero nos dois.

O AzureCortex usa a ação pública MoveToDestinationAction com busca incremental. O CSV inclui tanto aproximação dentro de dois blocos como chegada precisa, colisões e erro final. A ação do AzureCortex terminou a 2,047–2,252 blocos do centro e somou zero chegadas pelo critério de precisão em 15 tentativas. Esse resultado caracteriza a tolerância e a configuração desta ação. A arena mede um mob por vez com os chunks da pista ativos. Tempos em ticks são o indicador primário. Os tempos de CPU e MSPT da navegação são diagnósticos e variam com aquecimento e carga da máquina. [Dados da 2.1.2](NAV_2_1_2.csv) · [Comparação com 2.1.1 no mesmo protocolo](NAV_2_1_1_MESMO_PROTOCOLO.csv) · [AzureCortex usado](https://www.curseforge.com/minecraft/mc-mods/azurecortex/files/9261821).

### Voo e água

| Entidade | 2.1.2 padrão | Vanilla |
|---|---:|---:|
| Abelha em voo | 80 ticks | 116 ticks |
| Bacalhau na água | 272 ticks | 269 ticks |

O destino tem deslocamento horizontal de 17 blocos e fica dois blocos acima da partida. O teste revelou que o controlador do peixe requer navegação ativa para aplicar impulso. O driver aquático agora entrega a rota calculada ao navegador da entidade e verifica o próximo nó durante a execução. Uma tentativa experimental de traçar uma linha direta na água perdeu chegadas e foi retirada. [Antes da integração com o navegador](VOO_AGUA_ANTES_DA_CORRECAO.csv) · [Experimento descartado](VOO_AGUA_EXPERIMENTO_DESCARTADO.csv). A abelha chegou antes, mas percorreu 18.82 blocos, contra 17.46 do vanilla. O voo foi medido em ar livre e a piscina tem água parada. Correntes, cavernas submersas e voo em espaços estreitos seguem sem validação física. [Dados de voo e água](VOO_AGUA_2_1_2.csv).

### Decisão de um companheiro

O ensaio comparou Cognition.selector com FirstApplicableBehaviour e CustomBehaviour do SmartBrainLib 1.16.11. Diante de três sinais, o mob deve escolher uma ação entre fugir, seguir, investigar ou patrulhar. O cenário usa o mesmo porco, a mesma sequência pseudoaleatória e ações pontuais. Cada implementação passou por 2.359.296 decisões medidas em três JVMs, todas corretas.

A mediana das três medianas por JVM foi **17.20 ns por decisão** no Chunk Observatory e **32.05 ns** no SmartBrainLib. Cada JVM teve oito rodadas de aquecimento e doze medidas por biblioteca, em ordem alternada. Esses números incluem o ciclo de ativar e encerrar a ação e conferir a resposta. O custo de sensores, a navegação e o tick integral do Brain ficam fora desse ensaio. [Resultados por rodada](DECISAO_2_1_2.csv) · [SmartBrainLib 1.16.11](https://modrinth.com/mod/smartbrainlib/version/O5EpeqI3).

### Carga de perseguição

| Mobs | IA média (ms/tick) | IA p99 (ms) | Tick do servidor p99 (ms) | Ticks com trabalho vencido / 200 | Intervalo entre decisões p95 / p99 (ticks) |
|---:|---:|---:|---:|---:|---:|
| 10 | 0.0808 | 0.3233 | 2.9853 | 0 | 4 / 4 |
| 50 | 0.1618 | 0.4472 | 2.4262 | 0 | 4 / 4 |
| 100 | 0.3824 | 2.5435 | 6.8634 | 4 | 4 / 5 |
| 250 | 0.6216 | 2.0024 | 9.1745 | 5 | 4 / 4 |
| 500 | 1.1966 | 2.9284 | 13.7037 | 199 | 5 / 7 |
| 1000 | 2.2226 | 2.7299 | 37.0846 | 199 | 9 / 27 |

A arena usa dois clientes de protocolo, 120 ticks de aquecimento e 200 ticks medidos por condição. O orçamento nominal é de 2 ms e 256 atendimentos por tick. O runtime verifica o tempo entre atendimentos. Um callback em andamento pode ultrapassar o orçamento. A tabela usa a repetição isolada, após encerrar os demais ensaios. O intervalo medido entre decisões inclui a cadência configurada e o atraso de fila. Os atendimentos do agendador incluem atualização de rota. Os dados de carga medem o cenário dentro do Observatory. O cliente de protocolo emitiu avisos de decodificação de dados de registro e ambos os jogadores permaneceram presentes no ensaio. A execução em cliente gráfico continua pendente. [Segunda medição, com sobreposição parcial de outro servidor de teste](CARGA_REPETICAO_2_1_2.csv). [Carga completa, incluindo controles sem agentes](CARGA_2_1_2.csv).

### Correções e testes de regressão

- A comparação de assinaturas Java cobriu os 37 tipos públicos preexistentes no pacote de API. Um arquivo de região gerado na 2.1.1 foi lido e atualizado pela 2.1.2, depois reaberto pelas duas versões com os mesmos totais. [Resultado do teste de compatibilidade](COMPATIBILIDADE_2_1_2.txt).
- O agendador preserva o despertar solicitado dentro e fora do programa. Em uma fila com três agentes e uma vaga por tick, cada um recebeu duas decisões nos seis ticks do teste. O ensaio de saturação foi executado na etapa da correção de agendamento. O CSV correspondente contém uma medição anterior às otimizações finais de navegação.
- O sensor visual verifica até dois jogadores por decisão. O teste em servidor confirmou que o jogador mais próximo atrás de uma parede deixa de ocultar o segundo jogador visível.
- A fila de alterações por gravar e o buffer de recuperação comportam 16.384 pares de chunk e jogador cada. Em saturação, agregam dados de chaves existentes, descartam novas chaves excedentes e registram a quantidade perdida. O teste injetou falhas em duas regiões, confirmou que outra região continuou gravando e verificou a recuperação sem contagem duplicada.
- O driver terrestre considera diagonais, valida as laterais, reutiliza colunas durante a busca de mobs largos e revalida trechos curtos no mundo atual. A suíte cobre as quatro combinações de passagens laterais em uma esquina. Mobs bloqueados por um obstáculo novo podem replanejar no tick seguinte. Os testes já existentes de GOAP, memória, A*, regiões e comandos passaram na compilação de entrega.

### O que falta

A prioridade terrestre é reduzir a demora até o primeiro movimento e as colisões junto à parede, medindo também o custo por agente. Sob carga, convém separar a latência de um pedido de despertar do intervalo normal de decisão e medir a memória alocada por rota. O comparativo de IA ainda precisa cobrir ações longas, interrupções e retomada, com sensores equivalentes nos concorrentes. A adoção por modpacks requer testes de convivência com objetivos vanilla, servidor integrado e mais controladores de terceiros. A licença declarada pelo projeto-base permanece `Unspecified`. Não há base para afirmar liderança em todos esses eixos.

[Plano e comandos de reprodução](BENCHMARK_PLAN.md) · [Integração Java](API.md) · [Pesquisa e referências](RESEARCH_REPORT.md).
