# Integração Java

Use o JAR do LearnerLib como dependência do mod consumidor e declare `chunkobservatory` como dependência no manifesto NeoForge. O runtime fica disponível a partir de `ServerAboutToStartEvent`. Para acessar a sessão, use `Observatory.get(server)`. Para entidades próprias, anexe no `EntityJoinLevelEvent` no lado servidor. O runtime remove o agente quando a entidade sai. Reanexe ao entrar novamente no nível, mantendo o ID do programa para recuperar memória.

```java
import dev.chunkobservatory.api.Cognition;
import dev.chunkobservatory.api.Observatory;
import dev.chunkobservatory.api.RouteSearch;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;

static void attachInvestigator(Mob mob, ServerLevel level) {
    var api = Observatory.get(level.getServer());
    if (api.agent(mob) != null) {
        return;
    }
    api.attach(mob, ResourceLocation.fromNamespaceAndPath("examplemod", "investigator"),
            Observatory.Settings.DEFAULT, new Cognition.Action<>() {
                @Override
                public Cognition.Status tick(Observatory.Agent agent) {
                    var clues = agent.evidence().snapshot(agent.now());
                    var clue = clues.stream()
                            .max(java.util.Comparator.comparingDouble(item -> item.confidence(agent.now())))
                            .orElse(null);
                    if (clue == null || clue.confidence(agent.now()) < 0.25) {
                        agent.movement().stop();
                    } else {
                        agent.movement().moveTo(BlockPos.containing(clue.position()),
                                RouteSearch.Mode.GROUND, 1.0);
                    }
                    return Cognition.Status.RUNNING;
                }
            });
}
```

O exemplo é para mobs cujo controlador de movimento é governado pelo programa. Objetivos vanilla ou de terceiros que comandem o mesmo `MoveControl` podem disputar a posição. Use `Cognition.Action.stop` para encerrar efeitos e rotas ao trocar de ação. O exemplo escolhe a posição observada. Um consumidor pode usar a previsão para interceptar ou adaptar um ponto ao seu perfil de terreno.

- `activity(level, chunk, uuid)` consulta dados atuais e persistentes. UUID nulo agrega jogadores. Uma consulta simultânea pode receber `RejectedExecutionException`. Use `server.execute` para tratar o resultado se for tocar no mundo. Evite chamar `join()` durante um tick.
- `recent(uuid)` retorna células e a trilha recente do perfil ativo. Dormir numa cama reforça a hipótese quando já há pelo menos 600 ticks de presença no chunk. Sem sono recente, a hipótese exige retornos separados com permanência, tempo acumulado e construção. A proporção de quebras reduz a confiança. A idade reduz o peso das evidências. O método `territory(minimumTicks)` agrupa células adjacentes na dimensão da residência. O perfil volta a ficar ativo quando o jogador entra novamente.
- `signal` aceita audição, vibração e trilha com raio limitado. A percepção depende de distância, obstrução e cadência. `publish/shared` troca uma evidência por grupo e dimensão.
- `RouteSearch` faz busca incremental e pode receber um custo por célula e uma regra por aresta. `Observatory.path` executa uma busca sobre `RouteSearch.Grid` imutável. As células são ordenadas em `(y * depth + z) * width + x`. Zero bloqueia. De 1 a 255 define o custo. O worker não valida colisões do mundo. Quando a grade muda, descarte ou revalide o caminho.
- O driver usa uma coluna de terreno até 0,98 bloco de largura e uma área de 3 × 3 até 2,98 blocos, com altura máxima de 4 blocos. Para mobs largos, a rota exige apoio e espaço em todas as colunas. Voo e natação dependem do `MoveControl` do mob. O [guia de GeckoLib](#geckolib-opcional) mostra como acionar uma animação a partir do programa.
- `EncounterDirector` é uma política por jogador, mantida pelo seu mod. A API não cria encontros automaticamente. Passe a confiança, a saúde, a exposição e a cobertura que o seu programa observou. O seu mod aplica emboscada, retirada ou interação ambiental conforme sua mecânica.
- Use `limits` para configurar os limites por servidor e `stats` para registrar duração, ocupação e pressão. O orçamento é cooperativo. Faça ações curtas e seccione planejamentos com `Goap.Search.advance`.

A API deve ser invocada na thread do servidor. Evidências e perfil são carregados pelo salvamento regular do Minecraft. O blackboard transitório é recriado na adesão. `SpatialProfile`, `Route` e observações são snapshots, enquanto `Evidence`, `Blackboard` e `Movement.Driver` pertencem ao agente da sessão.


## GeckoLib opcional

Instale [GeckoLib NeoForge 4.9.6](https://modrinth.com/mod/geckolib/version/k7D9pAsm) quando o mod consumidor definir animações. Em um `GeoEntity`, registre o controlador e o nome usando `AnimationController.triggerableAnim`. No programa do servidor, pode disparar uma animação quando uma ação começa.

```java
import dev.chunkobservatory.api.GeckoAnimation;

GeckoAnimation.trigger(agent.mob(), "movement", "lunge");
```

A API retorna `true` quando despacha a chamada ao GeckoLib. O mod consumidor define o controlador, a animação e os assets no cliente. Para evitar reiniciar a animação a cada callback, faça a chamada na transição de estado. Para desenvolvimento, `./gradlew -PwithGeckoLib runServer` inclui a biblioteca no classpath do servidor de teste. O JAR do LearnerLib é distribuído separadamente.


## Agendamento e visão na versão 2.1.2

Os intervalos de `Settings` controlam a frequência de percepção e decisão. Uma rota em `PLANNING` ou `MOVING` pode avançar a cada tick dentro do orçamento global. Uma rota bloqueada volta a ser avaliada nas decisões seguintes. Em `Stats`, `callbacks` conta atendimentos do agendador, incluindo os dedicados apenas ao movimento. Um mod que precisa medir decisões deve contá-las no próprio programa.

`Agent.wake()` solicita uma decisão para, no máximo, o próximo tick elegível. Uma chamada de dentro do programa também funciona. O orçamento pode adiar o atendimento. Pedidos repetidos preservam a posição de um agente já vencido na fila.

A visão registra até um jogador por decisão. Verifica primeiro o candidato elegível mais próximo. Se houver oclusão, verifica um segundo candidato, alternado entre as varreduras. Cada decisão faz no máximo duas consultas de linha de visão.

### Execução de rotas

No chão, o driver considera passos diagonais quando o corpo cabe nas duas passagens laterais. Pode seguir um trecho curto diretamente quando toda a área varrida pelo corpo tem piso e espaço livre. Essa verificação usa o mundo atual. A busca pode reutilizar colunas durante o planejamento de mobs largos. Se a busca diagonal atingir o limite de 384 estados, o driver tenta novamente com passos cardinais e o mesmo limite. Isso pode custar uma segunda busca incremental. As buscas públicas em grade preservam as regras de vizinhança anteriores.

No modo aquático, mobs com `WaterBoundPathNavigation` recebem a rota do Observatory através do navegador da própria entidade. Isso permite o uso de controladores de peixe que só impulsionam o mob durante uma navegação ativa. Um navegador que já esteja executando outra rota tem prioridade até liberá-la. Os demais controladores continuam recebendo os waypoints pelo `MoveControl`.

### Eventos urgentes na 2.1.3

Quando um evento do seu mod exigir uma reação imediata de uma entidade específica, registre o evento no estado do agente e chame `agent.wake()` na thread do servidor. O programa lê esse estado e escolhe a ação. Por exemplo, um companheiro pode receber um pedido de parada e interromper seu movimento na decisão seguinte. O despertar pode ocorrer no mesmo tick de jogo se o pedido chegar antes da passagem do agendador.

Pedidos repetidos para o mesmo agente ocupam uma única posição. Ao disputar o orçamento, pedidos de despertar e atendimentos normais se alternam. A prioridade atravessa a virada do tick, inclusive quando há apenas uma vaga por tick. Um agente removido sai de ambas as filas. Sinais sensoriais emitidos por `signal` continuam sujeitos ao alcance, à evidência e à cadência de percepção.

Com trabalho vencido no tick anterior, uma rota ativa pode receber sua próxima fatia em dois ticks e a busca usa até quatro unidades por atendimento. Com a fila em dia, a rota volta a ser elegível a cada tick com até doze unidades. Um prazo de decisão mais próximo continua tendo precedência. A política compartilha o mesmo orçamento de tempo e atendimentos com a percepção.

Para companheiros ou NPCs que precisam decidir com frequência mesmo longe dos jogadores, passe `Observatory.Settings.RESPONSIVE` ao chamar `attach`. Esse perfil usa intervalos de 4 ticks perto e 10 longe. O padrão usa 4 e 24. Ambos têm alcance de 32 blocos, visão, sinais e memória persistente. Use o perfil por entidade conforme o comportamento desejado. O intervalo configurado é um prazo de agendamento e pode ser ultrapassado sob carga.

Um consumidor pode usar uma chave de memória para passar o pedido de parada do evento ao programa do mob. Chame `pedirParada` no evento e `aplicarParada` no início da decisão. Se ela retornar `true`, encerre essa decisão antes de emitir uma nova rota.

```java
private static final Cognition.Key<Boolean> PARAR =
        new Cognition.Key<>("meumod:parada_urgente", Boolean.class);

static void pedirParada(Observatory.Agent agente) {
    agente.blackboard().set(PARAR, true, agente.level().getGameTime() + 40);
    agente.wake();
}

static boolean aplicarParada(Observatory.Agent agente) {
    if (!Boolean.TRUE.equals(agente.blackboard().get(PARAR, agente.now()))) {
        return false;
    }
    agente.movement().stop();
    agente.blackboard().remove(PARAR);
    return true;
}
```

### Obstáculos que surgem durante um atalho terrestre

O driver verifica o trecho que está executando. Enquanto segue um atalho, também pode verificar até quatro pontos subsequentes num raio inferior a oito blocos, com intervalo mínimo de dois ticks entre essas inspeções. Um bloqueio detectado libera o replanejamento na fatia atual de busca. O orçamento do agendador continua valendo e a verificação consulta apenas terreno carregado.

## Visão de entidades vivas (2.1.5)

Com a visão habilitada em Settings, o sensor padrão procura jogadores elegíveis. Na thread do servidor, configure um agente com `agent.visionTargets(Sheep.class, sheep -> !sheep.isInvisible())`, por exemplo. O tipo restringe a consulta espacial e o predicado decide quais indivíduos interessam ao mob. O filtro substitui a seleção padrão desse agente e deve ser barato e sem efeitos colaterais. Reaplique-o quando o mod consumidor anexar um novo agente. Use `observed(uuid)` no callback para a observação atual e `evidence()` para a memória. A captura automática de sons mantém a política anterior.

## Lajes inferiores (2.1.6)

No modo terrestre, o driver usa a altura de meio bloco ao passar por lajes inferiores secas com mobs de até 0,98 bloco de largura. Para usar uma laje inferior como destino, informe a posição do bloco da laje. O driver verifica o espaço acima e segue pontos individuais nesse trecho. O requisito de verificar chunks carregados continua valendo.

## Escadas retas (2.1.7)

O driver terrestre pode usar o topo de blocos de escada reta e seca, colocados normalmente, como apoio para mobs de até 0,98 bloco de largura. As transições passam pelo eixo da escada. O driver aplica a mesma verificação de espaço disponível e usa pontos individuais ao atravessá-la. Para destinar o mob ao topo de um degrau, informe o bloco de ar acima da escada.

## LearnerLib 2.2.0 (candidato de desenvolvimento)

Todas as adições são opcionais e compatíveis com a 2.1.7: nenhuma assinatura pública foi removida ou alterada (ver `docs/API_SIGNATURES_2_2_0.txt` e `docs/COMPATIBILIDADE_2_2_0.txt`). Métodos novos em interfaces existentes são `default`. Todo o estado de agentes, memória, adaptação e squads pertence à thread do servidor; chamadas de outra thread lançam `IllegalStateException`.

### Perfis de configuração

`Observatory.Settings` ganhou constantes: `AMBIENT` (10/80 ticks, alcance 16, sem visão, sem persistência), `STANDARD` (igual a `DEFAULT`), `COMPANION` (2/10, alcance 32), `TACTICAL` (2/8, alcance 40) e `NPC` (4/20). `DEFAULT` e `RESPONSIVE` não mudaram.

### Navegação por geometria de colisão

O driver terrestre usa a geometria de colisão real (escadas em todas as orientações e formatos, lajes, camadas de neve, tapetes, alçapões, cercas, muros, portas e portões) e o volume do corpo. `NavigationProfile` descreve largura, altura, degrau, salto, queda segura e permissão de portas (record imutável; `with*` devolve cópias):

```java
var perfil = NavigationProfile.of(mob)          // derivado do mob: largura, altura, degrau, queda máxima
        .withBody(1.8, 2.6)
        .withStepHeight(1.0)
        .withSafeDrop(5)
        .withDoors(pos -> pos.closerThan(vila, 48)); // só abre portas de madeira com permissão
agente.movement().profile(perfil);               // null restaura o perfil derivado
```

Portas fechadas continuam obstáculos sem permissão. Terreno descarregado nunca é tratado como seguro e o driver nunca carrega chunks. Corpos que ocupam um número par de colunas (largura > 1) andam entre cantos de bloco e cabem em passagens de duas colunas.

`Movement.Driver` também oferece `failure()` (`Movement.Failure`: `UNREACHABLE`, `SEARCH_LIMIT`, `UNLOADED`, `OUT_OF_RANGE`, `UNSUPPORTED_BODY`, `INVALID_GOAL`, `STUCK`, `DOOR`), `remaining()`, `diagnostics()` (buscas, reparos locais, replanejamentos, expansões, rotas reutilizadas), `penalty(ToIntFunction<BlockPos>)` (custo extra de 0 a 64 por célula) e `share(RouteShare)` para reutilizar rotas de um squad. O destino pedido é resolvido para o nó ocupável mais próximo (até um bloco); quando nenhum serve, o driver informa `INVALID_GOAL`. Bloqueios na rota acionam reparo local antes de um replanejamento completo, e falhas repetidas no mesmo destino recuam 20/40/80/160 ticks. Quando o orçamento do agendador adia uma rota em `MOVING`, o mob mantém por até `Movement.STEER_TICKS` ticks o último alvo de waypoint já validado, em vez de parar; esse rumo não lê terreno nem muda o plano. `Movement.counters()` e `Movement.steeredTicks()` expõem contadores cumulativos de navegação para diagnóstico e benchmarks. Os drivers compartilham, dentro de um mesmo tick do servidor, os chunks carregados que já consultaram; o runtime chama `Movement.releaseChunks()` ao fim de cada tick, e quem avança drivers fora do runtime pode chamá-lo depois do próprio lote. `Movement.chunkLookups()` devolve consultas e acertos dessa tabela.

### Memória espacial e episódica

`agent.memory()` devolve uma `SpatialMemory` limitada (64 lugares por agente, até 256 em instâncias próprias). Cada `Place` tem tipo (`VISITED`, `LAST_KNOWN_TARGET`, `FREQUENT_ROUTE`, `DANGER`, `NAVIGATION_FAILURE`, `SAFE`, `RESOURCE`, `SHELTER`, `FOOD`, `PLAYER_ACTIVITY`, `ENCOUNTER`, `SEARCHED`, `CUSTOM`), dimensão, posição, sujeito opcional (UUID, nunca referência de entidade), fonte (`PERCEIVED`, `INFERRED`, `PREDICTED`, `SHARED`, `LEARNED`, `PROVIDED`), confiança com decaimento linear, idade, validade e reforços. Evidências repetidas no mesmo lugar se combinam como evidências independentes. `penalties(dimensão, relógio)` converte perigo e falhas de rota em custo de navegação:

```java
agente.memory().remember(SpatialMemory.Kind.DANGER, nivel.dimension(), pos, SpatialMemory.Source.PERCEIVED, 0.9, agente.now(), 2400);
agente.movement().penalty(agente.memory().penalties(nivel.dimension(), agente::now)); // ou Tactics.avoidRemembered(agente)
```

Com `Settings.persistent()`, memória e adaptação são salvas no mesmo anexo `chunkobservatory:memory` da 2.1.7, nas listas opcionais `places` e `adaptation`. Leitores 2.1.7 ignoram essas listas. A 2.2.0 lê anexos 2.1.7 sem alteração.

### Aprendizado comportamental leve

`agent.adaptation()` guarda estatísticas de sucesso e falha por chave, com meia-vida configurável (padrão 7.200 ticks), prior, bônus máximo (+25%), penalidade máxima (−50%) e no máximo 64 chaves (LRU). O ajuste é determinístico e explicável (`explain(chave, agora)`). `Tactics.learned(chave, pontuação, ação)` cria uma escolha de `Cognition.utility` cuja pontuação é ajustada pelo histórico e cujo resultado é registrado automaticamente. Nada usa redes neurais nem serviços externos.

### Observação, previsão e inferência

`Evidence.estimate(sujeito, agora)` funde as observações vivas de um sujeito e informa o tipo de conhecimento: `OBSERVED` (visto neste tick), `PREDICTED` (avistamento antigo extrapolado pela velocidade), `INFERRED` (som, vibração ou rastro) ou `SHARED` (comunicação do grupo). `observed` é a última posição realmente percebida. Sem observação viva não há estimativa: o agente não sabe onde está um alvo que nunca percebeu.

### Primitivas táticas

`Tactics` fornece ações reutilizáveis (uma instância por agente): `pursue`, `investigate` (aproximação, pontos de busca determinísticos, memória `SEARCHED`, abandono por tempo ou confiança; o objeto `Investigation` expõe fase e contadores), `retreat` (prefere lugares `SAFE` lembrados e registra `DANGER`), `patrol` (pula pontos com falha recente ou perigo), `guard`, `keepDistance`, `seekCover` (até 16 raios por decisão), `flank` (reserva posições no squad), `resumable` (interrompe e retoma um objetivo), `targets` (seleção contextual com histerese) e `learned`. As primitivas só movem o mob pelo driver, nunca teletransportam e só param o driver quando foram elas que o comandaram. As regras de jogo (ataque, dano, habilidades) continuam no mod consumidor.

### Seletor reativo

`Cognition.selector` tem memória: um filho em `RUNNING` continua no controle sem que os anteriores sejam reavaliados (comportamento da 2.1.7, mantido). Para que um ramo de prioridade maior interrompa o atual, use `Cognition.priority(List.of(Cognition.branch(condição, ação), ...))`: as condições são testadas a cada tick, o ramo anterior é parado antes de o novo agir e uma `FAILURE` passa para o próximo ramo elegível no mesmo tick.

### Grupos

`agent.squad(id)` coloca o agente no squad `id` do seu nível (no máximo 16 membros por squad padrão, 4 squads por agente, 256 squads por servidor). Um `Squad.Member` compartilha estimativas (`share`, no máximo 16 avistamentos no quadro, filtrados por alcance ao receber), reserva posições (`reserve`), disputa papéis com vagas (`claim`) e reutiliza rotas (`Movement.RouteShare`). Cada leitura custa no máximo o tamanho do quadro: a comunicação cresce linearmente com os membros. `Squad.Settings` define alcance, limite de membros e política de compartilhamento (`NONE`, `SIGHTINGS`, `FULL`). O membro sai do squad ao desanexar o agente.

### Inteligência espacial

`SpatialProfile` ganhou interpretações probabilísticas do perfil recente de um jogador: `hotspots`, `corridors` (fronteiras de chunk atravessadas repetidamente), `construction`, `abandoned` e `territoryCandidates`. `Observatory.field(nível)` devolve um `ActivityMap` decadente por chunk (presença, edições, visitantes distintos; meia-vida de 24.000 ticks, no máximo 4.096 chunks por dimensão) com `heat`, `hotspots` e `quiet`. Esses dados são do desenvolvedor do mod: nenhum agente os recebe automaticamente. Para dar contexto a uma criatura, passe explicitamente o que ela pode saber, por exemplo como lugares `PROVIDED` na sua memória.

### Agendamento

`agent.engage(ticks)` marca um agente como engajado (combate, perseguição): ele usa o intervalo próximo mesmo sem jogadores no alcance e fica fora da degradação. A degradação sob sobrecarga é opcional e vem desligada, mantendo o agendamento da 2.1.7: ative com `Observatory.degradation(true)` ou `/chunkobservatory degradation true`. Ativada, depois de 20 ticks consecutivos com atraso os agentes distantes e não engajados passam a usar o dobro do intervalo distante, e a degradação termina após 40 ticks sem atraso. A fila continua ordenada pelo instante devido, então nenhum agente deixa de ser atendido. `Observatory.metrics()` informa decisões concluídas, passos de movimento, despertares atendidos, atendimentos atrasados, atraso máximo, histograma de atraso, ticks degradados e agentes engajados. `stats().callbacks()` continua contando decisões e passos de movimento juntos. O orçamento padrão (2.000 µs, 256 callbacks) é um prazo cooperativo entre callbacks, não um limite de tempo real.

## Interação com o terreno e stalking (2.4.0-dev)

Tudo é opcional e vem desligado. Um driver sem `TerrainAccess` se comporta como na 2.3.0, e nenhuma assinatura pública existente mudou (ver `docs/API_SIGNATURES_2_4_0.txt`).

### TerrainAccess

`driver.terrain(acesso)` deixa o mob quebrar e colocar blocos quando a busca no chão não encontra rota (`UNREACHABLE` ou `SEARCH_LIMIT`). Uma busca A* por blocos planeja a passagem, com no máximo `withMaxChanges` mudanças (padrão 8, teto 32), e o executor faz uma mudança por vez, revalidando cada passo contra o mundo atual.

```java
var acesso = TerrainAccess.breaking(estado -> estado.is(BlockTags.DIRT) || estado.is(BlockTags.LOGS))
        .withDigging(true)                                   // cavar para baixo até um apoio dentro da queda segura
        .withPlacing(TerrainAccess.BlockSupply.counted(Blocks.COBBLESTONE.defaultBlockState(), 32)) // ponte e pilar
        .withPermission((mob, pos) -> !pos.closerThan(vila, 32))
        .withDrops(true);                                    // padrão: drops caem no chão
agente.movement().terrain(acesso);                           // null desliga
```

Cada mudança passa, nesta ordem, por: limites do servidor (seção `terrain` da configuração: `enabled`, `changesPerTick` = 8 por mundo, `agentCooldownTicks` = 10 por mob), regra `mobGriefing`, chunk carregado, altura de construção e borda do mundo, blocos proibidos (qualquer bloco com entidade, como baús e fornalhas, portais, bedrock, spawners e a tag `chunkobservatory:never_modify`), portas, blocos que seguram água, lava ou areia, o predicado do mod, `withPermission`, os `TerrainAccess.Guard` registrados com `TerrainAccess.addGuard` (para mods de proteção) e os eventos do NeoForge (`onEntityDestroyBlock`, `onBlockPlace`). Uma recusa desliga as mudanças daquele mob por 200 ticks e aparece em `driver.terrainRefusal()`. O tempo para quebrar segue a dureza do bloco e `withSpeed`. Material infinito só existe se o mod pedir (`BlockSupply.infinite`).

Limitações: só corpos de uma coluna (largura até 1 bloco, altura até 3). O planejamento só começa quando a busca no chão falha, então um desvio longo que existe é preferido a um atalho cavando. Rotas com mudanças não são compartilhadas no squad, e o `RegionMap` não é invalidado pelas mudanças do próprio mob (expira pelo prazo normal).

### Stalking

`Tactics.stalk(alvo, Tactics.Stalking)` segue um alvo que o agente vê, a `keep` blocos atrás dele e fora do cone de visão (custo extra nas células à frente do alvo). Quando o alvo olha para o agente, ele para no mesmo tick e procura cobertura num raio de `coverRadius` que não o aproxime do alvo; sem cobertura, fica parado. Depois de `patience` ticks sem ser visto, ou quando já está a `keep` blocos, aproxima-se por trás e devolve `SUCCESS` ao chegar a `reach`. Sem observação atual, vai até a última posição conhecida (`SEARCH`). `phase()` e `exposures()` expõem o estado. O stalker só lê o que o agente percebe: a posição observada e para onde o alvo olha.

O exemplo `AdaptiveExamples.intruder` junta stalking, investigação e acesso a terreno num zumbi vanilla.
