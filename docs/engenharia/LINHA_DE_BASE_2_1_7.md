# Linha de base verificada da 2.1.7

Todos os números deste documento foram **medidos** no GitHub Actions (`ubuntu-latest`, 4 vCPU
AMD EPYC, Temurin 21.0.13, heap máximo ~4 GB), servidor dedicado NeoForge 21.1.267 em mundo plano
com seed 731042. São medianas de 3 execuções com aquecimento descartado. O ambiente de nuvem não
representa o PC de um jogador: os valores absolutos servem para comparar versões entre si no mesmo
runner, não para prometer TPS a ninguém.

- Código medido: `main` (`ae2e0f1`, 2.1.7) com apenas o harness de medição do branch
  `phase/benchmark-infrastructure` (commit `20e20f2`), que adiciona contadores de diagnóstico ao
  `Movement` e não muda comportamento.
- Run de origem: CI `48922747513` (jobs `Scheduler benchmark`, `Navigation workload (wander)` e
  `Navigation workload (converge)`).
- Reproduzir: `gh workflow run CI --ref phase/benchmark-infrastructure`, ou localmente
  `./gradlew schedulerBenchmark` / `./gradlew workloadBenchmark` com as variáveis `OBS_*` descritas em
  [METODOLOGIA.md](METODOLOGIA.md).

## 1. Custo do agendador sem navegação

Porcos com agente anexado e decisões vazias (sem rota), 400 amostras de tick por execução.
`AI mean` é o tempo de `ObservatoryRuntime.runTick()` por tick.

| Entidades | MSPT sem agentes | MSPT com agentes | AI média (ms) | AI p99 (ms) |
|---:|---:|---:|---:|---:|
| 25 | 0,058 | 0,064 | 0,0044 | 0,058 |
| 100 | 0,051 | 0,067 | 0,0056 | 0,051 |
| 250 | 0,065 | 0,078 | 0,0127 | 0,126 |
| 500 | 0,081 | 0,096 | 0,0171 | 0,132 |
| 1000 | 0,164 | 0,200 | 0,0343 | 0,245 |
| 2000 | 0,275 | 0,337 | 0,0600 | 0,220 |

Leitura: o custo fixo do agendador é pequeno (cerca de 30 ns por agente por tick a 2000 agentes).
O que pesa é a navegação, abaixo.

## 2. Navegação sob carga

Arena plana cercada, obstáculos de pedra a cada 8 blocos, densidade constante (a arena cresce com a
população). Fases medidas na mesma JVM, mesma seed e mesmas posições:

- `none`: porcos sem IA própria nem agente (só a física do vanilla);
- `learnerlib`: agente LearnerLib com `Movement.Driver` buscando rota a cada objetivo;
- `vanilla`: porcos novos com os goals do próprio vanilla (passeio aleatório). É uma referência de
  custo com comportamento diferente, não o mesmo trabalho.

**wander**: cada porco escolhe um destino aleatório a até 12 blocos e outro ao chegar ou bloquear.
**converge**: grupos de 25 vizinhos seguem um alvo comum que muda a cada 160 ticks, em formação 5x5.

### wander

| Entidades | MSPT none | MSPT LearnerLib | MSPT vanilla | AI LearnerLib (ms) | Chegadas | Buscas |
|---:|---:|---:|---:|---:|---:|---:|
| 25 | 0,48 | 0,63 | 0,50 | 0,091 | 132 | 647 |
| 100 | 0,68 | 1,44 | 1,23 | 0,297 | 438 | 3 416 |
| 250 | 1,43 | 3,31 | 2,66 | 0,734 | 1 048 | 9 930 |
| 500 | 2,76 | 5,66 | 5,14 | 0,906 | 916 | 13 745 |
| 1000 | 5,37 | 10,15 | 10,41 | 1,043 | 892 | 12 076 |

### converge

| Entidades | MSPT none | MSPT LearnerLib | MSPT vanilla | AI LearnerLib (ms) | Chegadas | Buscas |
|---:|---:|---:|---:|---:|---:|---:|
| 25 | 0,56 | 0,81 | 0,56 | 0,149 | 47 | 822 |
| 100 | 0,87 | 1,57 | 1,55 | 0,293 | 238 | 3 092 |
| 250 | 1,72 | 3,40 | 3,10 | 0,741 | 501 | 8 313 |
| 500 | 3,15 | 6,61 | 5,86 | 1,157 | 513 | 9 659 |
| 1000 | 6,04 | 11,56 | 12,12 | 1,171 | 592 | 8 475 |

Nenhuma execução registrou rota bloqueada (`blocked = 0`) nem porco removido.

## 3. O que estes números mostram

**Medido:**

1. A maior parte do MSPT com muitas entidades é física e movimento do vanilla. Mesmo sem IA
   (`none`), 1000 porcos custam 5,4 a 6,0 ms por tick. Com LearnerLib ou vanilla, porcos andando
   dobram esse valor; o tempo do próprio `runTick()` é cerca de 1 ms disso.
2. O tempo de IA do LearnerLib para de crescer perto de 1 ms a partir de 500 agentes. Não é o
   orçamento de 2 ms que limita, e sim o teto de 256 atendimentos por tick: o agendador entra em
   modo de atraso, reduz o trabalho de movimento e adia agentes.
3. Esse teto custa comportamento. As chegadas por agente caem de cerca de 5,3 (25 agentes, wander)
   para 0,9 (1000 agentes). Com 250 agentes há 1 048 chegadas; com 1000 há 892. Agentes adiados param,
   porque o `MoveControl` do vanilla desiste do alvo após um tick sem novo comando.

**Limite desta linha de base:** a fase `vanilla` usa o comportamento padrão do porco, não os mesmos
objetivos, e não conta chegadas. Portanto a comparação de MSPT entre LearnerLib e vanilla não diz se
os dois cumprem o mesmo trabalho. A fase `pathnav` (adicionada depois desta medição) dirige o
`PathNavigation` do vanilla com os mesmos objetivos, a mesma cadência de decisão e a mesma contagem
de resultados. Até haver números dela, nenhum documento deve afirmar que o LearnerLib é mais ou menos
eficiente que o vanilla por objetivo cumprido.

## 4. Alvos derivados

- Reduzir o custo por busca de rota (alocação e tempo de `RouteSearch`).
- Evitar que agentes adiados parem, sem ler terreno fora do orçamento.
- Reduzir buscas redundantes em grupos (converge) sem reutilizar rotas entre corpos ou dimensões
  incompatíveis.
- Medir a fase `pathnav` para comparar com o vanilla por objetivo cumprido.
