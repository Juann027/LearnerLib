# Contatos com paredes, buscas em grupo e leitura de chunks (2.2.0)

Ramo `phase/2.2.0-group-routes`, empilhado sobre `phase/2.2.0-navigation-performance` (PR 2).
Números **medidos** no GitHub Actions (4 vCPU, Temurin 21.0.13) com o workflow `Compare`
(4 rodadas ABBA, base = ramo do PR 2 com o harness deste ramo). Razões derivadas estão marcadas.

## 1. Contatos com paredes: porcos andando ou parados

O harness agora separa os ticks contra parede em que o porco ainda andou mais de 0,05 bloco
(`wall_moving`) dos demais (parado ou empurrando a parede). Compare `48940124960`, lado base
(a 2.2.0 com as otimizações do PR 2):

| Cenário | Ticks contra parede | Desses, andando | Parado ou empurrando (derivado) |
|---|---|---|---|
| wander 500 | 12 830 | 4 350 | 66% |
| wander 1000 | 17 770 | 6 331 | 64% |
| converge 500 | 14 710 | 5 708 | 61% |
| converge 1000 | 19 500 | 7 778 | 60% |

Cerca de dois terços dos contatos são de porcos parados ou empurrando a parede, não de porcos
raspando nela enquanto seguem a rota. Isso apoia a hipótese de [RESULTADOS_2_2_0.md](RESULTADOS_2_2_0.md):
o excesso vem sobretudo de porcos esperando ou se empurrando, não do traçado das rotas. Ainda não
foi medido qual parte disso são porcos que já chegaram e se empurram no destino em grupo.

## 2. Onde está o custo do LearnerLib com 1000 agentes

Perfil JFR da thread do servidor com 1000 agentes (CI `48933600597`, ramo do PR 2), parcela de
**todas** as amostras da thread:

| Parte | wander | converge |
|---|---|---|
| LearnerLib inteiro | 12,0% | 10,0% |
| `LevelVolume.chunk` (tempo próprio) | 2,60% | 2,58% |
| Busca de rotas (maior entrada inclusiva da busca, `RouteSearch.offer`) | 0,93% | 0,57% |
| Seguir a rota (`Driver.follow`, inclusivo) | 1,86% | 0,95% |

Numa segunda execução (CI `48941917750`, depois da seção 3) a mesma entrada da busca ficou em
1,57% (wander) e 2,12% (converge). As entradas inclusivas se sobrepõem e o JIT junta métodos, então
servem como ordem de grandeza, não como soma.

Leitura:

- Só a consulta de chunk do LearnerLib era cerca de um quarto do tempo próprio dele.
- A busca de rotas, mesmo com todas as buscas dos grupos, fica entre 0,6 e 2,1% das amostras. Eliminar
  toda busca repetida em grupos economizaria no máximo essa fatia; o ganho realista é menor.
- O compartilhamento de rotas por `Squad` da 2.2.0 exige o mesmo destino exato e origem a até 1
  bloco. Na formação 5 x 5 do cenário `converge` cada membro tem destino próprio, dois blocos
  distante do vizinho, então esse compartilhamento nunca seria usado ali (análise do código, não
  medido).

Por isso este ramo atacou primeiro a leitura de chunks e deixou a deduplicação de buscas em grupo
como proposta (seção 4).

## 3. Chunks lidos uma vez por tick

Os drivers passam a ler chunks por uma tabela compartilhada dentro do tick do servidor: guarda só
chunks carregados, é esvaziada quando o tick muda e é liberada por `Movement.releaseChunks()` ao
fim de cada tick do runtime e no `close()`. Nenhuma referência de chunk sobrevive ao tick que a
leu, como já valia para o cache de uma entrada por driver.

Primeira versão (até 32 chunks), Compare `48940124960`:

| Cenário | Tempo de IA | MSPT | Acertos na tabela |
|---|---|---|---|
| wander 250 | -4,8% (-8..-3) | -2,4% | 97% |
| converge 250 | -4,8% (-10..-0) | ruído | 97% |
| converge 500 | -4,0% (-6..-0) | ruído | 90% |
| wander 1000 | -2,7% (-5..+0) | ruído | 48% |
| converge 1000 | -3,1% (-3..-2) | ruído | 57% |

Com 1000 agentes a arena tem mais chunks que a tabela comportava. Segunda versão (até 256 chunks),
Compare `48941917741`:

| Cenário | Tempo de IA | MSPT | Acertos na tabela |
|---|---|---|---|
| converge 250 | -7,4% (-20..-5) | -2,5% (-17..-2) | 97% |
| wander 250 | -6,2% (-8..-2) | ruído | 97% |
| converge 500 | -3,4% (ruído) | ruído | 95% |
| wander 500 | ruído | ruído | 95% |
| converge 1000 | -5,1% (-9..+35, uma rodada ruidosa) | ruído | 92% |
| wander 1000 | -0,6% (ruído) | +1,0% (ruído) | 92% |

No perfil JFR com a tabela maior (CI `48941917750`), `LevelVolume.chunk` saiu da lista de tempo
próprio; o topo passou a ser `TerrainModel.bodyClear` e `support`. Chegadas, distância andada e
alocação não mudam além do ruído.

**Decisão:** mantida. O ganho é pequeno (3 a 7% do tempo de IA quando mensurável) e em parte das
células fica dentro do ruído; não há piora consistente em nenhuma.

### 3.1 Correções antes da integração (revisão do Juan, 12/12 à tarde)

- A tabela agora separa as entradas por dimensão (chave = posição do chunk + mundo), confere a cada
  acerto se o chunk ainda está carregado por completo (`FullChunkStatus.FULL`) e é esvaziada no fim
  de todo tick do servidor (`ServerTickEvent.Post`, prioridade mínima), na descarga de chunk, na
  descarga de mundo, no desligamento e em `ObservatoryRuntime.close()`. Fora da thread do servidor
  a tabela não é usada nem pode ser limpa.
- `Driver.moveTo` com um destino novo descarta o rumo guardado para o steering adiado.
- API pública: só acréscimos em relação a `89199db` (`Counters`, `counters()`, `STEER_TICKS`,
  `steeredTicks()`, `Driver.steer(long)`, `releaseChunks()`, `chunkLookups()`).

### 3.2 Verificações num servidor dedicado

Suíte `benchmarks/src/steering`, passo "Chunk table and deferred steering checks" do CI. Resultado
**medido** no CI `48997149628` (commit `cd39506`): 12 de 12 verificações passaram.

| Verificação | Resultado |
|---|---|
| Fora da thread do servidor | tabela ignorada, nada contado, limpeza externa ignorada |
| Driver usado fora do runtime | tabela vazia no tick seguinte |
| Duas dimensões no mesmo tick | sem entradas compartilhadas; a rota do Nether continua bloqueada pela própria parede |
| Chunk que deixa de estar carregado dentro do tick | entrada descartada, driver novo recebe `UNLOADED` |
| Steering adiado: obstáculo, buraco, troca de destino, descida, corpo largo 1,8 x 2,6 | chega ou para igual ao controle sem adiamento; ninguém cai no buraco; ultrapassagem na troca de destino 0,29 contra 0,21 bloco |

### 3.3 Comparação final antes do merge

Compare `48997149685` (base = ramo do PR 2 com este harness), versão final:

| Cenário | Tempo de IA | Objetivos |
|---|---|---|
| wander 100 | -6,1% (-9..-4) | -4,2% (-6..-2) |
| wander 250 | -12,6% (-14..-1) | ruído |
| wander 500 | -8,7% (-22..-7) | ruído |
| wander 1000 | -7,2% (-11..-2) | -0,6% (-2..+0) |
| converge 100 a 1000 | ruído | -0,8% em 1000 (-1..-0), demais ruído |

As quedas de objetivos de -4% (wander 100) e -0,8% (converge 1000) são pequenas e ficam dentro da
variação entre execuções vista antes; estão listadas em vez de chamadas de ruído.

### 3.4 Custo do steering adiado com muitos agentes

Workflow `Scale` `48997738178` (2 repetições, só fase LearnerLib e base sem IA). **Medido**:

| Agentes | Modo | Tick (ms) | Tempo de IA (ms) | `steerAll` (ms/tick) | Visitados por passada | Steerados por tick |
|---|---|---|---|---|---|---|
| 1000 | wander | 12,6 | 1,47 | 0,15 | 1000 | 607 |
| 2000 | wander | 23,3 | 1,74 | 0,28 | 2000 | 832 |
| 4000 | wander | 43,1 | 2,02 | 0,48 | 4000 | 841 |
| 1000 | converge | 11,4 | 1,29 | 0,13 | 1000 | 552 |
| 2000 | converge | 22,1 | 1,69 | 0,31 | 2000 | 804 |
| 4000 | converge | 42,5 | 2,10 | 0,56 | 4000 | 858 |

`steerAll` cresce de forma linear (cerca de 0,12 a 0,15 µs por agente visitado) e com 4000 agentes
chega a um quarto do tempo de IA, mas 79% das visitas não fazem nada. A otimização está no ramo
seguinte (`phase/2.2.0-terrain-performance`). O tick fica acima de 40 ms com 4000 porcos andando,
quase todo na física vanilla dos porcos (`entity_ms` 38 ms contra 22 ms com os mesmos porcos
parados). 5000 agentes não cabem: o runtime aceita no máximo 4096 (`MAX_AGENTS`); mudar esse limite
é decisão do Juan.

## 4. Proposta para buscas em grupo (não implementada)

Reaproveitar o "tronco" da rota de um colega de squad: do nó dela mais perto da minha origem até o
nó mais perto do meu destino, com buscas curtas só nas pontas, e revalidação de cada waypoint pelo
corpo de quem recebe (como `RouteShare` já faz). Teto estimado a partir da seção 2: até cerca de
15% do tempo do LearnerLib com 1000 agentes. Riscos: porcos na mesma faixa podem se empurrar mais
(seção 1) e muda o comportamento de squads existentes. Fica para decisão do Juan antes de
implementar.

## 5. Próximos alvos

1. `TerrainModel.bodyClear` e `support`, agora o maior tempo próprio do LearnerLib.
2. `steerAll` visitando só quem tem rumo válido.
3. Medir quantos contatos com parede são de porcos que já chegaram ao destino.
