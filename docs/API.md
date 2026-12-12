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

Os intervalos de `Settings` controlam a frequência de percepção e decisão. Uma rota em `PLANNING` ou `MOVING` pode avançar a cada tick dentro do orçamento global. Uma rota bloqueada volta a ser avaliada nas decisões seguintes. Em `Stats`, `callbacks` conta atendimentos do agendador, incluindo os dedicados apenas ao movimento. Um mod que precisa medir decisões deve contá-las no próprio programa. Quando o orçamento adia uma rota em `MOVING`, o mob mantém por até `Movement.STEER_TICKS` ticks o último alvo de waypoint já validado, em vez de parar. Esse rumo não lê o terreno nem muda o plano; chegada, obstáculos e novos waypoints continuam sendo verificados no próximo atendimento.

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
