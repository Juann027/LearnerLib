# Scheduler em escala (PR 5, ramo `phase/2.2.0-scheduler-scale`)

Medições no GitHub Actions (4 vCPU, Temurin 21). Medido, estimado e teórico estão separados; resultados dentro do ruído não contam como ganho.

## O que mudou

| Commit | Mudança | Padrão alterado? |
|---|---|---|
| dd92f99 | Fila de agentes devidos em heap indexado (antes `TreeSet`), mesma ordem de atendimento | Não |
| a7c4b16 | Limite de agentes registrados configurável (`maxAgents`, padrão 4.096, teto 65.536); `capacity()`; `/chunkobservatory agents`; config `scheduler.*` | Não |
| 930c2d7 | Referência de steering liberada ao desregistrar o agente | Não |
| ba4917c, 6c73b37 | Limites adaptativos opt-in (`Observatory.Adaptive`, config `scheduler.adaptive*`) | Não (desligado) |
| d13a3a9 | Tabela de nós do `TerrainModel` encolhe após busca com mais de 1.024 nós | Não |
| f1293a3 | Com fila cheia, a fatia da busca só cai de 12 para 4 nós quando acabou o tempo, não o número de atendimentos | Sim, comportamento interno: buscas terminam em menos ticks |

Agentes registrados, agentes atendidos por tick, orçamento de tempo por tick e limite de atendimentos por tick são valores separados. `capacity()` informa registrados, vagas livres, atendidos no último tick, agentes ainda devidos, maior espera, uso do orçamento e os limites efetivos.

## Por que os objetivos param de crescer entre 2.000 e 4.000 agentes (medido)

Com os limites padrão (2 ms, 256 atendimentos por tick), a partir de ~1.000 agentes todo tick gasta os 256 atendimentos (102 mil decisões em 400 ticks em 2.000 e em 4.000). O teto que segura é o número de atendimentos, não o tempo: a IA usa 1,2 a 1,5 ms dos 2 ms. Com 4.000 agentes cada um decide metade das vezes e leva ~3x mais para chegar. Nenhum agente fica sem decisão.

## Resultados

Correção das fatias (Compare 49016158770, pareado, 3 rodadas): objetivos +8,4 / +11,5 / +8,6% em wander 1.000 / 2.000 / 4.000 e +4,3 / +8,3 / +7,5% em converge, todos os intervalos acima de zero; mediana até a chegada −2 a −11%; tempo de IA +1,4 a +6,1%.

Código novo com padrão (Compare 49012614402, 25 a 1.000 agentes): ruído em quase tudo; possível custo de +4,9% (+1..+11) de IA em converge 1.000; heap retido igual.

Limites adaptativos 8 ms / 1.024 / alvo 40 ms com espera-alvo de 3 ticks (Scale 49017846727, 2 repetições):

| Agentes | Modo | Objetivos padrão | Objetivos adaptativo | IA ms | MSPT médio |
|---|---|---|---|---|---|
| 500, 1.000 | ambos | igual | igual | igual (limite não subiu) | igual |
| 2.000 | wander | 5.181 | 7.874 (+52%) | 1,26 → 1,82 | 22,0 → 22,5 |
| 2.000 | converge | 3.394 | 4.758 (+40%) | 1,10 → 1,45 | 17,8 → 18,0 |
| 4.000 | converge | 3.138 | 7.734 (+146%) | 1,26 → 2,53 | 33,8 → 35,4 |
| 4.000 | wander | 5.001 | 5.243 | igual | tick já acima de 85% do alvo: não subiu |

Cenários grandes (Scale 49016160374, padrão): 8.192 agentes funcionam, IA 1,2–1,4 ms por tick, sem starvation, mas MSPT de 62–69 ms contra 39–46 ms sem LearnerLib, quase tudo na física vanilla dos porcos andando. Objetivos caem para ~3.100 porque cada agente decide a cada ~33 ticks. 16.384 não terminou no limite de 40 minutos do runner. O travamento visto antes em 5.000+ era o watchdog vanilla do harness (100 TPS com ticks de 60 ms), não do LearnerLib; os workflows agora usam `max-tick-time=-1`.

Memória (Scale 49011591198): heap retido com LearnerLib menos sem LearnerLib ≈ 27 MB em 2.000, 18 MB em 4.000, 38 MB em 8.192, ou ~5 a 14 KB por agente (estimativa a partir de uma repetição).

## Limitações

- Os limites adaptativos medem o tick do servidor do início até o fim do trabalho do scheduler; trabalho de outros mods depois disso não entra na conta.
- O alvo de 40 ms e o teto 8 ms/1.024 são valores de teste, não recomendação.
- Um único tipo de runner; números absolutos variam entre runners, por isso as conclusões usam comparações dentro da mesma execução.

## Próximos gargalos

- Acima de ~4.000 agentes, o custo dominante é a física vanilla das entidades que andam, não a IA.
- Revalidação de rota (4,2% das amostras) e busca (2,4%) continuam os maiores custos da IA.
- Colisões e aglomeração: próxima fase do programa.
