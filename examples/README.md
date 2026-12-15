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
