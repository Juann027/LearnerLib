# Pesquisa do Chunk Observatory

Alvo fixado em Minecraft Java 1.21.1, NeoForge 21.1.267 e Java 21, preservando o identificador e os arquivos do mundo da versão fornecida. A auditoria comparou código-fonte público com metadados de distribuição. O [índice](REPOSITORY_INDEX.md) fixa as revisões, o [mapa de código](SOURCE_CODE_MAP.md) aponta as implementações inspecionadas e a [auditoria de licenças](LICENSE_AUDIT.md) delimita a integração.

Sensores com cadência configurável aparecem no SmartBrainLib. A seletividade do Lithium mostra o benefício de indexar trabalho ativo e retirá-lo quando deixa de ser necessário. O uso de chunks carregados pelo MineColonies reduz buscas, mas seu cache referencia chunks vivos. Uma busca cooperativa pode trabalhar com amostras conservadoras no servidor e uma busca assíncrona futura deve consumir apenas cópias imutáveis.

AzureCortex oferece seleção de metas, execução e memória temporal. O contrato `chooseGoal` delega a decisão ao consumidor. Uma busca GOAP explícita tem valor em ações com dependências e custo, mas deve operar com limites de expansão. Utilidade com histerese é suficiente quando a escolha é entre perseguir, investigar e recuar. Árvores compõem a execução da escolha. As três técnicas podem ser usadas independentemente.

O procedimento de stalking do Midnight Lurker repete buscas em volumes próximos e ordena candidatos para verificações de visão. O observatório pode entregar sinais compartilhados, enquanto a criatura conserva inferências próprias baseadas nas observações. O diretor pode modular frequência e tensão sem acesso automático à localização do jogador. A residência é uma hipótese que exige permanência repetida e evidência de uso. Horas passadas num chunk, por si só, medem atividade.

A autoria do ZIP original e sua licença devem ser confirmadas antes de qualquer republicação sob MIT. As alternativas e os limites de desempenho estão na [análise](PERFORMANCE_ANALYSIS.md) e no [plano experimental](BENCHMARK_PLAN.md).
