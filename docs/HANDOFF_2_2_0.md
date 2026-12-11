# Handoff do ciclo 2.2.0

Documento para continuar o trabalho sem depender da conversa que o produziu. Leia também [AGENTS.md](../AGENTS.md).

## Repositório e estado

| Item | Valor |
|---|---|
| Repositório | https://github.com/Juann027/LearnerLib |
| Ramo de base | `main`, commit `ae2e0f1a3bed98c9b967a08d5f3e2d78938201b0` (LearnerLib 2.1.7) |
| Ramo de trabalho | `phase/2.2.0-adaptive-intelligence` |
| Versão do candidato | `2.2.0-dev` (`build.gradle` e `neoforge.mods.toml`) |
| Estado remoto | Ver a seção "Publicação" ao final. O envio ao GitHub depende de permissão de escrita da sessão. |
| Release | Nenhuma. Nada foi mesclado em `main`. |

### Commits do ciclo (do mais antigo ao mais novo)

| Commit | Conteúdo |
|---|---|
| `cf1730d` | Checkpoint 2 (parte 1): `TerrainModel`, `NavigationProfile`, reparo local, causas de falha, suíte de geometria, testes de terreno |
| `98b5442` | Checkpoint 3: `SpatialMemory`, `Adaptation`, `Squad`, `Tactics`, `Evidence.estimate`, campo de atividade, interpretações de `SpatialProfile`, perfis de `Settings`, degradação do agendador, 32 testes |
| `f2ed5b8` | Destino resolvido por pegada para corpos de largura par. Correção da expectativa do zigue-zague para aranhas. |
| `9c6a457` | Suíte de validação em servidor dedicado |
| `c5c2bb2` | Início robusto (mob sobre degrau), posse do movimento nas primitivas, suíte de demonstração, teste de corpo largo |
| `11cd6cc` | Preserva resultados brutos de `f2ed5b8` |
| `eb9176f` | Exemplos 2.2.0, versão `2.2.0-dev`, listagens de assinaturas, compatibilidade |
| `734e0a1` | `Cognition.priority`, verificação dos exemplos no mundo, documentação de arquitetura e limites |
| `e34224d` | Memo por passo na revalidação de rota (investigação de custo) |
| `29083e3` | Degradação sob sobrecarga opcional e desligada por padrão, mais o comando `/chunkobservatory degradation` |
| `4bb92c6` | Resultados de validação, demonstração e exemplos em `29083e3`; assinaturas públicas |
| (seguintes) | Resultados de desempenho e documentação final; ver `git log` |

## O que foi implementado

Resumo; os detalhes estão em [LEARNERLIB_2_2_0_ARCHITECTURE.md](LEARNERLIB_2_2_0_ARCHITECTURE.md) e na [API](API.md#learnerlib-220-candidato-de-desenvolvimento).

- **Navegação:** colisão real para piso e espaço livre (escadas em todas as orientações e cantos, lajes, neve, tapetes, alçapões, portas e portões), perfis por entidade, nós de canto para corpos de largura par, portas com permissão, quedas seguras, reparo local, recuo após falhas, diagnósticos, rotas compartilhadas, resolução robusta de início e destino.
- **Cognição:** memória espacial, adaptação, estimativas por tipo de conhecimento, primitivas táticas, squads e seletor reativo.
- **Espacial:** interpretações do perfil recente e campo de atividade por chunk.
- **Agendamento:** engajamento, degradação graciosa e métricas.
- **Ferramentas:** suítes de geometria, validação, demonstração e exemplos 2.2.0, e `run-suite.sh` com porta, mundo mantido e argumentos extras.

## Decisões de arquitetura

1. **Sem sistemas paralelos.** A memória nova (`SpatialMemory`) complementa `Evidence` (sujeitos efêmeros) e persiste no mesmo anexo. As táticas são `Cognition.Action`s, e a adaptação ajusta `Cognition.utility`.
2. **A busca terrestre continua incremental na thread do servidor,** porque lê o mundo vivo. O worker só recebe grades imutáveis (`Observatory.path`).
3. **Corpos de largura par centrados em quinas.** É o que permite passagens de duas colunas. O custo é a precisão de chegada: quando o corpo não cabe centrado no bloco pedido, ele para na quina, a cerca de 0,7 bloco do centro.
4. **Sem escalada.** Aranhas são tratadas como corpos terrestres largos.
5. **A telemetria espacial é do consumidor, não dos agentes,** para evitar onisciência.
6. **A degradação só atinge agentes distantes e não engajados,** para não trocar qualidade por números de benchmark.
7. **`selector` mantém a semântica da 2.1.7.** O comportamento reativo fica em `priority`.

## Mudanças de API e configuração

- Somente adições: a listagem completa está em [API_SIGNATURES_2_2_0.txt](API_SIGNATURES_2_2_0.txt), comparada com [API_SIGNATURES_2_1_7.txt](API_SIGNATURES_2_1_7.txt).
- Configuração nova: constantes de `Observatory.Settings`, `NavigationProfile`, `Adaptation.Settings` e `Squad.Settings`. O orçamento padrão (2.000 µs, 256 callbacks) e as configurações `DEFAULT` e `RESPONSIVE` não mudaram.
- Persistência: listas opcionais `places` e `adaptation` no anexo `chunkobservatory:memory`. O formato regional não mudou.
- Comportamento: o driver aceita mais terrenos, como descrito no [CHANGELOG](../CHANGELOG.md).

## Resultados

Todos em [LEARNERLIB_2_2_0_VALIDATION.md](LEARNERLIB_2_2_0_VALIDATION.md):

- Build e 35 testes JUnit aprovados, `trackerTest` OK, compatibilidade de API e de formato regional OK.
- Regressão de navegação contra a 2.1.7: igual ou melhor em todos os percursos.
- Geometria: Observatory 171/172 de acordo com a expectativa física, vanilla 148/168, com a ressalva sobre aranhas que escalam.
- Validação em servidor dedicado: 10/10.
- Demonstração: 32/32 marcos.
- Exemplos 2.1.x e 2.2.0: aprovados.
- Desempenho pareado: agendamento ocioso sem regressão. Perseguição com custo por passo maior (ver regressões conhecidas) e MSPT igual ou menor.
- JAR candidato: `build/libs/learnerlib-2.2.0-dev.jar` (gerado por `./gradlew build`; não versionado). SHA-256 do build final neste ambiente: ver `docs/LEARNERLIB_2_2_0_VALIDATION.md`.

## Dados brutos

| Pasta | Conteúdo |
|---|---|
| `benchmarks/results/2.2.0/baseline-2.1.7/` | Suítes de navegação na base |
| `benchmarks/results/2.2.0/candidate-cf1730d/`, `candidate-f2ed5b8/`, `candidate/` | Suítes de navegação em cada etapa do candidato (`candidate/` = `c5c2bb2`) e as três execuções de geometria (`geometry-run1..3`) |
| `benchmarks/results/2.2.0/validation/` | Validação (`main*`, `restart*`) |
| `benchmarks/results/2.2.0/demo/` | Demonstração |
| `benchmarks/results/2.2.0/examples/` | Arenas dos exemplos |
| `benchmarks/results/2.2.0/perf/` | Agendamento e perseguição pareados com a base, e execuções com JFR |
| `docs/*.csv` | Dados históricos das versões anteriores (preservados) |

## Reprodução

```bash
git clone https://github.com/Juann027/LearnerLib && cd LearnerLib
git checkout phase/2.2.0-adaptive-intelligence
./gradlew build                                         # JAR + testes
git worktree add ../baseline-2.1.7 ae2e0f1              # base para comparação
for s in dynamic "" stairs terrain slab-safety mobility; do
  benchmarks/run-suite.sh . benchmarks/navigation.gradle /tmp/nav-${s:-default}.csv OBS_NAV_SUITE=$s
  benchmarks/run-suite.sh ../baseline-2.1.7 benchmarks/navigation.gradle /tmp/base-nav-${s:-default}.csv OBS_NAV_SUITE=$s
done
benchmarks/run-suite.sh . benchmarks/geometry.gradle /tmp/geometry.csv OBS_GEOMETRY_REPEATS=1
benchmarks/run-suite.sh . benchmarks/validation.gradle /tmp/validation.csv
KEEP_WORLD=1 benchmarks/run-suite.sh . benchmarks/validation.gradle /tmp/restart.csv OBS_VALIDATION_PHASE=restart
benchmarks/run-suite.sh . benchmarks/demo.gradle /tmp/demo.csv
benchmarks/run-suite.sh . examples/run.gradle /tmp/examples.csv
benchmarks/run-suite.sh . benchmarks/run.gradle /tmp/sched.csv
CHASE_CLIENTS=1 NODE_PATH=<pasta com minecraft-protocol@1.68.0> benchmarks/run-suite.sh . benchmarks/chase.gradle /tmp/chase.csv
python3 benchmarks/compat.py <learnerlib-2.1.7.jar> build/libs/learnerlib-2.2.0-dev.jar
```

Rode um ensaio por vez em cada diretório. Para medir tempo, mantenha a máquina sem outra carga e intercale base e candidato.

## Regressões conhecidas

- **Funcional:** nenhuma regressão encontrada nos ensaios pareados.
- **Custo por passo de movimento:** cerca de 2 µs a mais por passo no ensaio de perseguição, por causa da avaliação de terreno por geometria de colisão. Isso dá +5% a +27% de tempo de IA abaixo da saturação (três pares; o ruído da base chega a 18%). Com o orçamento saturado, cabem até 28% menos callbacks (500 agentes). O MSPT não piorou. A investigação está documentada (JFR, instrumentação em `perf/instrumented/`, memo de revalidação). Próximo passo sugerido: cachear a validade de segmentos por impressão digital dos estados de bloco, ou reduzir avaliações de vizinhos no planejamento.
- **Degradação:** a degradação sob sobrecarga dobrava o intervalo de agentes distantes sem ganho de MSPT. Agora é opcional e vem desligada.

## Limitações e itens não verificados

Ver [LIMITATIONS.md](LIMITATIONS.md). Os principais:

- não houve teste com cliente gráfico;
- não há escalada;
- a precisão de chegada de corpos de largura par é limitada;
- `RouteShare` só foi verificado em teste unitário;
- o campo de atividade não é persistido;
- a matriz completa de carga não foi medida (só agendamento ocioso e perseguição);
- os concorrentes não foram reexecutados.

## Próxima fase recomendada

1. Precisão de chegada de corpos de largura par quando o centro não comporta o corpo: escolher a quina mais próxima do centro pedido ou aceitar o destino a menos de um bloco, de forma configurável. Validar com geometria e regressão.
2. Modo de escalada (aranhas) com perfil próprio e ensaio de geometria.
3. Matriz de carga completa (navegação ativa, obstáculos dinâmicos, investigação, interrupções, multijogador, telemetria) a 20 TPS, com JFR, nas populações de 10 a 1.000.
4. Cliente gráfico real (Xvfb está disponível no contêiner de desenvolvimento; os exemplos 2.1 já rodaram assim em ciclos anteriores).
5. Persistência opcional do campo de atividade.
6. Revisão do dono e decisão sobre mesclar em `main` e publicar 2.2.0.
