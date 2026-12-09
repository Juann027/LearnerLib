# Roadmap de evolução

## Entregue na versão 2.0

Compatibilidade binária de dados do observatório 1.0, uma API Java no mesmo JAR, supervisão de agentes opt-in, busca incremental e assíncrona com limites, evidência por entidade, perfis recentes por jogador, inferência de residência, decisões componíveis, controle local e diretor opcional.

## Entregue na versão 2.1

Evidência de residência por sono e retornos sustentados, com redução do peso da mineração intensa. Comando administrativo de perfil. O driver considera o volume de mobs largos, aproveita um cache compacto por busca, corta verificações verticais redundantes em terreno plano e revalida a rota diante de mudanças. A ponte GeckoLib dispara animações registradas pelo consumidor. O ensaio de perseguição observa dois jogadores conectados e diferentes populações de agentes.

## Entregue na versão 2.1.1

O driver emite o próximo waypoint no mesmo callback em que alcança o anterior. A suíte cobre caminhos ponderados, movimento vertical na grade aquática e arestas direcionais. O ensaio de navegação terrestre compara a biblioteca, o vanilla e a ação de navegação do AzureCortex.

## Navegação e controle especializado

Evoluir a amostragem para tiles versionados com invalidação por alteração de bloco. Validar estabilidade de rotas longas antes de adicionar hierarquia entre regiões. Perfis geométricos para entidades grandes, multiparte e rastejantes precisam de envelopes que cubram toda pose e transições. Paredes e teto exigem superfícies direcionais, aderência, gravidade e sincronização. Saltos de vão e escavação exigem validação balística ou política de quebra e autorização do servidor. Steering de multidão merece índice e orçamento próprios.

## Percepção e adaptação

Ajustar os limiares de residência com amostras de bases, mineração, AFK e transporte. Evoluir o agrupamento por adjacência para territórios com fronteiras e reconhecimento estrutural por sinais locais, com invalidação explícita. Acrescentar propagação acústica por materiais, rastros contínuos e estados de personalidade, emoção e papéis de grupo quando houver consumidores que possam testar o resultado. A aprendizagem implementada nesta versão é acumulação e decaimento de evidências e adaptação de tensão entre encontros.

## Animação

Definir o contrato servidor-cliente de pose e fases de movimento. Root motion, motion warping, locomoção procedural e IK dependem de controladores e testes de colisão e sincronização por perfil de entidade.

## Carga e distribuição

Repetir o ensaio com carga variada, clientes de jogo convencionais e métricas de alocação e CPU. Medir a pressão de gravação em mundos persistentes e implementar spool de deltas caso regiões inválidas persistam. Confirmar os direitos do projeto-base antes de republicar sob MIT.
