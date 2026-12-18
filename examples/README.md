# Exemplos de integração

Os três programas mostram como um mod consumidor pode usar o LearnerLib para um companheiro, um animal que procura abrigo e um NPC que patrulha. O exemplo usa porcos na arena para verificar movimento sem depender de entidades ou assets adicionais.

`ExamplePrograms.companion` recebe uma função que resolve o dono no servidor. A rota de seguimento é interrompida quando o dono chega a dois blocos, sai da dimensão ou morre. `shelter` recebe um teste de ameaça e a posição do abrigo. `patrol` percorre em sequência pontos definidos pelo mod. As funções são chamadas na thread do servidor. Use um fornecedor de dono que resolva a entidade pela identidade da sessão caso o dono possa reconectar.

Os exemplos registram um objetivo vanilla com prioridade 2 e a flag `MOVE`. Um objetivo prioritário que usa a mesma flag pode tomar o controle. Nesse caso, o objetivo do exemplo para o driver e só envia uma rota quando recupera a flag. Chamar `Handle.detach()` libera o agente e remove o objetivo do exemplo. Entidades próprias devem ser registradas pelo consumidor no `EntityJoinLevelEvent` do servidor. Escolha uma prioridade compatível com os demais objetivos do seu mob.

Para verificar o comportamento em servidor dedicado, use `./gradlew -I examples/run.gradle runServer` num mundo plano descartável. A arena verifica que o companheiro se aproxima, o animal chega ao abrigo e a patrulha vai até o primeiro ponto e retorna. Também verifica que um objetivo vanilla de prioridade maior toma e devolve a flag de movimento e que os agentes saem do runtime ao desanexar. A linha `OBS_EXAMPLES PASS` indica sucesso. O servidor encerra ao completar o teste.

O JAR de produção da biblioteca exclui estes exemplos. Para incorporá-los ao seu mod, copie `ExamplePrograms.java`, use o namespace do seu mod nos identificadores e declare a dependência NeoForge `chunkobservatory`. O código de `ExampleSmoke` pertence à arena de teste.


## Jogo solo

Execute `./gradlew -I examples/run.gradle -I examples/integrated.gradle runClient` e abra um mundo plano descartável. Para entrar automaticamente em uma pasta de mundo que já existe em `run/saves`, passe `-PexampleWorld=nome_da_pasta`. O servidor integrado executa as mesmas verificações e fecha o mundo ao concluir. Confira `OBS_EXAMPLES PASS` no log do cliente. O cliente gráfico NeoForge 1.21.1 passou no ensaio em uma tela virtual com renderização por software.

## Invasor (2.4.0)

`AdaptiveExamples.intruder` é um zumbi vanilla que persegue jogadores que viu sem se deixar ver. Ele segue fora do campo de visão, se esconde atrás de cobertura quando o jogador olha para ele, se aproxima por trás e investiga a última posição conhecida quando perde o contato. Quando o caminho está fechado, quebra blocos macios, cava para baixo e faz ponte ou pilar com 32 pedregulhos por invasor. As configurações de terreno estão em `intruderTerrain()`.

Toda mudança passa pelas verificações da biblioteca: a regra `mobGriefing`, blocos protegidos, blocos com entidade (baús, fornalhas), a tag `chunkobservatory:never_modify`, os limites do servidor na seção `terrain` da configuração (8 mudanças por tick por mundo e 1 por NPC a cada 10 ticks) e qualquer `TerrainAccess.Guard` que um mod de proteção registre. Os drops caem no chão. O corpo precisa ter no máximo um bloco de largura e três de altura.

A arena verifica com essas configurações que um zumbi preso numa sala de terra sai cavando e chega ao destino. A linha `OBS_INTRUDER PASS` indica sucesso. A perseguição a jogadores não é verificada na arena porque o servidor de teste não tem jogadores. A suíte de terreno (`-I benchmarks/terrain.gradle`) verifica o stalking com um porco.

### Teste manual contra um jogador

1. Na branch `phase/2.4.0-terrain-interaction`, execute `./gradlew -I examples/run.gradle -I examples/playtest.gradle runClient`. Nesse modo as arenas automáticas ficam desligadas e o jogo não fecha sozinho.
2. Crie um mundo plano com cheats ativados e use `/gamemode survival` (o invasor ignora jogadores no criativo) e `/time set night` (o zumbi queima de dia).
3. Invoque o zumbi com `/summon minecraft:zombie ~8 ~ ~ {Tags:["examplemod_intruder"]}`. O log mostra `OBS_PLAYTEST intruder attached`. Esse zumbi perde os objetivos vanilla e não ataca, porque atacar fica a cargo do mod que usa a biblioteca.
4. Observe:
   - De costas para ele, o zumbi segue a alguns blocos de distância.
   - Quando você olha para ele, ele para ou vai para trás de cobertura e não se aproxima enquanto é observado.
   - Alguns segundos sem ser visto, ele chega por trás a cerca de dois blocos.
   - Se você sumir de vista, ele vai até a última posição em que viu você.
   - Fechado numa cabana de terra ou pedra, ele quebra blocos ou cava até você. Baús, fornalhas e blocos mais duros que pedregulho, como ferro e obsidiana, ficam intactos. Com `/gamerule mobGriefing false` ele não altera nenhum bloco.
5. O teste falha se o zumbi andar na sua direção enquanto é observado, atacar, quebrar baú ou fornalha, alterar blocos com `mobGriefing` desligado ou se o jogo travar.
