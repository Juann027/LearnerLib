# Arquitetura da biblioteca

O JAR mantém o ID `chunkobservatory`. O pacote público `dev.chunkobservatory.api` organiza os módulos. O runtime é criado por servidor. O consumidor anexa um programa a um mob pela função `Observatory.attach` na thread do servidor e escolhe os sensores e a persistência. Uma nova entidade traz sua própria instância do programa. Em saída de nível, o runtime remove o agente da fila.

O núcleo de cognição, percepção e navegação é reutilizável por qualquer mob integrado. A telemetria por jogador e a política de encontros são componentes que o consumidor chama explicitamente. Animais, NPCs, companheiros e chefes podem ter programas próprios sobre os mesmos contratos.

| Módulo | Responsabilidade |
|---|---|
| `Observatory` | Sessão, agendamento de IA, telemetria, sinalização, worker A*, orçamento e estatísticas. |
| `Cognition`, `Goap` | Contrato de ação, interrupção, árvores, utilidade, estados hierárquicos, blackboard e busca de plano. |
| `Evidence`, `Environment` | Conhecimento local, percepção, confiança, previsão e consultas/interações de blocos. |
| `SpatialProfile` | Atividade por chunk e dimensão, trilha recente e residência provável. A telemetria fica acessível via API explícita. |
| `RouteSearch`, `Movement` | A* relativo ao perfil de terreno, busca incremental e grade imutável, validação de waypoint e steering. |
| `EncounterDirector` | Tensão variável, escalada, recuo e cooldown por jogador. Ações e spawns são definidos pelo consumidor. |

O scheduler usa o relógio do runtime. A memória sensorial usa o relógio do nível, com separação de dimensão e ID de programa. A telemetria recente usa o tempo do Overworld e é serializada como attachment NeoForge do jogador. O histórico regional original fica em disco e é acessível por UUID mesmo quando o jogador está offline. `recent` lê um jogador com perfil ativo. O agente recebe a percepção pelos sensores e pode optar por compartilhar apenas evidência localizada com seu grupo.

O movimento físico usa o `MoveControl` do mob. Mods consumidores podem integrar controladores de voo ou água e usar o A* sobre sua representação de passabilidade. A física, a colisão e operações com blocos do mundo vivem na thread do servidor. O worker recebe valores, nunca objetos vivos de mundo. Métodos que retornam futuros podem concluir em threads distintas da principal.
