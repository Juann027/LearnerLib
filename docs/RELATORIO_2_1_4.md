# Chunk Observatory 2.1.4 — desvios com obstáculos dinâmicos

O driver terrestre volta a planejar na mesma fatia em que detecta um bloqueio. Durante um atalho, também verifica até quatro pontos subsequentes a menos de oito blocos do mob, com intervalo mínimo de dois ticks. Cada ponto usa as mesmas verificações de espaço, piso e terreno carregado do driver. Quando expira o tempo de um ponto de passagem, o driver ainda espera pelo menos um tick antes de replanejar.

## Paredes colocadas durante a rota

As células mostram medianas de três tentativas por combinação, todas com chegada válida. O perfil da biblioteca é o padrão. A reação lateral começa quando o deslocamento em Z atinge 0,25 bloco em relação à posição no momento da inserção.

| Tick de inserção | Navegador | Chegada (ticks) | Inserção até desvio lateral (ticks) | Ticks com colisão horizontal |
|---:|---|---:|---:|---:|
| 12 | 2.1.3 | 118 | 25 | 9 |
| 12 | 2.1.4 | 110 | 9 | 7 |
| 12 | Vanilla | 110 | 23 | 5 |
| 28 | 2.1.3 | 115 | 7 | 7 |
| 28 | 2.1.4 | 114 | 6 | 7 |
| 28 | Vanilla | 126 | 23 | 19 |

O cenário de tick 28 cobre a chegada à parede com o mob mais adiantado. Os mobs mantêm os UUIDs gerados pelo jogo. Isso pode variar a fase inicial do agendador. As execuções têm uma entidade por vez e permitem comparar ticks simulados. Medições de CPU ficaram fora do critério de aceite, pois algumas execuções de desenvolvimento coincidiram na mesma máquina. [Base 2.1.3](PAREDES_2_1_3.csv) · [Dados da 2.1.4](PAREDES_2_1_4.csv).

## Regressões

O Observatory chegou ao destino em 30 de 30 percursos da suíte terrestre e 6 de 6 percursos físicos de voo e natação. A compilação e os testes Gradle passaram. A comparação com a 2.1.3 verificou as assinaturas públicas e o ciclo de leitura, atualização e releitura de um arquivo de região. [Terra](NAV_2_1_4.csv) · [Voo e água](VOO_AGUA_2_1_4.csv) · [Compatibilidade](COMPATIBILIDADE_2_1_4.txt).

As duas variações iniciais também ficaram registradas. A primeira combinou replanejamento imediato com um atalho de alcance maior. A segunda manteve o alcance original do atalho e inspecionou dois pontos posteriores. A versão testada para a entrega mantém o alcance original e inspeciona até quatro pontos. [Primeiro experimento](EXPERIMENTO_REPLANEJAMENTO_IMEDIATO.csv) · [Segundo experimento](EXPERIMENTO_INSPECAO_DOIS_PONTOS.csv) · [Como reproduzir](BENCHMARK_PLAN.md).
