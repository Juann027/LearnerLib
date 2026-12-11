# Limitações conhecidas (2.2.0-dev)

Lista do que a biblioteca não faz, do que não foi verificado e de onde a documentação ou os números exigem cautela. Itens com prova experimental remetem ao relatório de validação, [LEARNERLIB_2_2_0_VALIDATION.md](LEARNERLIB_2_2_0_VALIDATION.md).

## Navegação

- **Sem escalada.** O driver não escala paredes. Corpos de aranha (1,4 × 0,9) são tratados como terrestres largos: não passam por vãos de um bloco, que aranhas vanilla atravessam escalando.
- **Sem saltos de vão, natação terrestre mista, escavação ou colocação de blocos.** Rotas que exigem pular buracos horizontais não são planejadas.
- **Portas:** só portas de madeira (ou que abrem à mão) são abertas, e só com permissão explícita do perfil. Alçapões e portões fechados não são abertos pelo driver. Portões abertos são atravessáveis.
- **Precisão de chegada de corpos largos:** corpos que ocupam um número par de colunas (largura entre 1 e 2) planejam por quinas de bloco. Quando o corpo não cabe centrado no bloco de destino, param na quina, a cerca de 0,7 bloco do centro (1 das 172 tentativas da suíte de geometria).
- **Limites de corpo:** até 2,98 blocos de largura e 4 de altura. Entidades multiparte (dragão, criaturas compostas) não são modeladas.
- **Busca local:** a busca terrestre tem alcance limitado (expansões por tick e janela de busca). Rotas longas entre regiões não têm planejamento hierárquico.
- **Terreno descarregado** encerra a busca com `UNLOADED` em vez de aproximar. O mob não se aproxima "às cegas".
- **Voo e água** usam os modos da 2.1.x, sem perfis geométricos novos. Os resultados de voo e natação foram mantidos, mas não ampliados.
- **Pontuação de custo:** `penalty` soma no máximo 64 por célula.

## Cognição

- As primitivas de `Tactics` são blocos de construção. Não decidem regras de combate, dano ou habilidades, e a qualidade final depende da composição feita pelo consumidor.
- `Tactics.seekCover` gasta de 1 a 16 testes de linha de visão por tick de decisão, sobre no máximo 16 candidatos. Em terreno muito fechado pode não achar cobertura.
- `Evidence.estimate` prediz por extrapolação linear da última velocidade observada, sem modelo de intenção.
- `Adaptation` aprende por chaves escolhidas pelo consumidor. Não generaliza entre chaves.
- `Squad` não tem dimensão própria: o runtime mantém um mapa de squads por nível. Squads criados manualmente com `new Squad(...)` ficam sob responsabilidade do consumidor.
- Memória e adaptação só persistem com `Settings.persistent()` e só para mobs com o anexo. A memória de agentes não persistentes some ao descarregar.

## Inteligência espacial

- `ActivityMap` só acumula com jogadores presentes no nível e não é persistido: reinicia vazio a cada inicialização do servidor. O histórico persistente continua sendo o armazenamento regional da 2.1.x.
- Hotspots, corredores, construção, abandono e território são heurísticas probabilísticas. Nenhuma delas prova residência ou propriedade.

## Agendamento e desempenho

- O orçamento é cooperativo: um callback lento não é interrompido. O tempo de IA pode exceder o orçamento pelo custo do callback em andamento.
- A degradação é opcional e só alonga o intervalo de agentes distantes e não engajados. Uma população grande de agentes próximos ou engajados pode ainda saturar o orçamento, e o atraso aparece no histograma de `metrics()`.
- Os números de MSPT medidos neste contêiner (4 vCPU compartilhadas) têm ruído considerável. Ver o relatório de validação para repetições e dispersão.

## Validação

- **Não houve teste com cliente gráfico real.** Os ensaios usam servidor dedicado; o ensaio de perseguição usa clientes de protocolo (`minecraft-protocol`), não o cliente do jogo.
- Os exemplos `AdaptiveExamples.territorial`, `boss`, `hostile` (por som) e `heavyWalker` foram exercitados no mundo (`AdaptiveSmoke`). Os ramos que dependem da visão de um jogador (perseguição do hostil, companheiro, alvo do chefe por visão) não foram, porque a arena não conecta jogadores. As primitivas equivalentes foram exercitadas com entidades na suíte de demonstração.
- A integração GeckoLib continua opcional e não foi testada com o GeckoLib carregado neste ciclo.
- Bibliotecas concorrentes não foram executadas neste ciclo. A comparação com o vanilla foi feita na suíte de geometria, e com o AzureCortex existe apenas nos relatórios históricos da 2.1.4.
