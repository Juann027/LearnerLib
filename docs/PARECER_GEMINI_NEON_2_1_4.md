# Leitura do parecer do Gemini Neon sobre a 2.1.4

O Sonnet priorizou percepção entre mobs e ergonomia da cognição. O Gemini Neon acrescentou questões concretas sobre licença, telemetria obrigatória e representação de terreno. Esta leitura confronta os dois textos com a implementação e os ensaios existentes.

| Questão | Verificação |
|---|---|
| Visão e audição | A visão e a captura automática de eventos vanilla filtram jogadores. A API pública de sinais aceita uma origem por UUID. Isso permite ao consumidor modelar sons de outros mobs hoje. |
| Adoção | O pacote avaliado pelo Neon antecede os exemplos executáveis de companheiro, abrigo e patrulha. O servidor inicializa o rastreador e observa jogadores elegíveis a cada tick. Uma opção para desligar a coleta seria útil para mods que só usam IA. A licença declarada é Unspecified. Sua escolha depende do titular dos direitos. |
| Navegação | O driver testa o espaço ocupado e a sustentação do piso, com bloqueios para fluidos ou perigos conforme o modo. Isso justifica testar geometrias parciais. Não se pode concluir pela leitura que toda escada ou laje falha em toda orientação. O degrau de bloco inteiro dos ensaios anteriores é um caso distinto. |
| Planejamento | A fila GOAP usa custo acumulado e os fatos são representados em 64 bits. Não há ensaio que estabeleça um limite prático de 10 a 30 ações por plano. |
| Tempo de CPU | O orçamento é cooperativo. O p99 de zero ticks mede reação a alertas dirigidos em um ensaio. Capacidade limitada das filas e esse resultado não garantem um teto rígido de MSPT nem ausência de retenção de memória. |
| Concorrentes | O teste de companheiro já existe, inclusive com 100 e 500 mobs. Com 500, os três completaram 3.000 roteiros cada. O Observatory teve o menor p95 do adaptador e o AzureCortex o menor p95 do tick inteiro. Sensores, cadência e navegação foram uniformizados. A integração nativa de ponta a ponta continua aberta. A comparação de custo com MineColonies não foi medida. |

## Prioridade técnica

Visão filtrada de entidades vivas e captura opcional de sinais de mobs devem ser medidas separadamente. Um rebanho pode gerar muitos passos por tick e disputar o anel com sinais relevantes. Medir detecção correta, latência p95/p99, perda de sinais e tempo total do tick sob carga. Em paralelo ao desenho de API, usar vanilla como referência em lajes superiores e inferiores, escadas em ambos os sentidos e portas abertas e fechadas. Registrar chegada, colisão e tempo até o destino antes de escolher entre ampliar o driver e integrar a navegação vanilla.

Fontes no pacote: ChunkObservatory.java, ObservatoryRuntime.java, Observatory.java, Movement.java, Goap.java, LICENSE_AUDIT.md, RELATORIO_2_1_3.md, RELATORIO_COMPANHEIROS_CARGA_2_1_4.md e examples/README.md. Esta revisão usou os resultados existentes.
