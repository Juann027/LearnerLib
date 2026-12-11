# Guia para agentes de código

LearnerLib (mod ID `chunkobservatory`) é uma biblioteca de percepção, memória, decisão e navegação para mods NeoForge. Minecraft 1.21.1, NeoForge 21.1.267, Java 21, Gradle 8.14 pelo wrapper, ModDevGradle 2.0.148.

Comece por [docs/HANDOFF_2_2_0.md](docs/HANDOFF_2_2_0.md): estado atual, ramo, commits, resultados e próximos passos.

## Regras invioláveis

- Não renomear o mod ID `chunkobservatory`, o pacote `dev.chunkobservatory.api`, comandos, anexos (`chunkobservatory:memory`, `chunkobservatory:profile`) nem o diretório `<mundo>/chunk_observatory`.
- Não remover nem alterar assinaturas públicas existentes. Verificar com `python3 benchmarks/compat.py <jar antigo> <jar novo>` e com a listagem `docs/API_SIGNATURES_*.txt`.
- Formatos persistentes: só acrescentar campos opcionais. Leitores antigos devem ignorá-los e leitores novos devem aceitar dados antigos.
- Estado de mundo mutável só na thread do servidor. Trabalho em outras threads recebe cópias imutáveis e filas limitadas.
- Nunca carregar chunks para planejar. Terreno descarregado não é seguro.
- Nunca teletransportar mobs para esconder falhas de navegação, nem em benchmarks.
- Recursos novos são opt-in. O comportamento padrão de consumidores antigos não muda.
- Sem dependências obrigatórias novas. GeckoLib continua opcional. Concorrentes só entram como ferramentas de ensaio fora do JAR.
- Não fazer merge em `main` nem publicar releases sem autorização do dono.
- Não descartar resultados de ensaio ruins. Resultados brutos ficam em `benchmarks/results/` e em `docs/*.csv`.

## Comandos

```bash
./gradlew test                  # testes JUnit (src/test), sem servidor
./gradlew build                 # compila, roda test e trackerTest, gera build/libs/learnerlib-<versão>.jar
./gradlew -I examples/run.gradle runServer   # arena dos exemplos; espera OBS_EXAMPLES PASS (mundo descartável)
benchmarks/run-suite.sh . benchmarks/navigation.gradle /tmp/nav.csv OBS_NAV_SUITE=stairs
benchmarks/run-suite.sh . benchmarks/geometry.gradle /tmp/geo.csv OBS_GEOMETRY_REPEATS=1
benchmarks/run-suite.sh . benchmarks/validation.gradle /tmp/val.csv
benchmarks/run-suite.sh . benchmarks/demo.gradle /tmp/demo.csv
```

Os ensaios de servidor abrem um servidor dedicado em mundo plano novo (semente 215012) e gravam as linhas `OBS_*` no arquivo de saída. Cada um leva de 1 a 10 minutos. Não rode dois ao mesmo tempo no mesmo diretório (eles compartilham `run/`). Para paralelizar, use uma worktree separada e `SERVER_PORT` diferente. Medidas de tempo exigem a máquina sem outra carga.

## Mapa do código

- `src/main/java/dev/chunkobservatory/`: runtime interno (`ObservatoryRuntime`, rastreador, armazenamento regional, `ActivityField`, `StoredMemory`).
- `src/main/java/dev/chunkobservatory/api/`: API pública. Navegação em `Movement`, `TerrainModel`, `NavigationProfile` e `RouteSearch`. Cognição em `Cognition`, `Goap`, `Evidence`, `SpatialMemory`, `Adaptation`, `Tactics` e `Squad`. Telemetria em `SpatialProfile` e `ActivityMap`.
- `src/test/`: testes JUnit. `src/trackerTest/`: testes do rastreador rodados por `check`.
- `benchmarks/src/<suíte>/`: harnesses de servidor dedicado, ativados por scripts de init em `benchmarks/*.gradle`.
- `examples/`: exemplos de integração, ativados por `-I examples/run.gradle` (não entram no JAR).
- `docs/`: documentação em português, relatórios por versão e dados brutos.

## Convenções

Documentação e mensagens de commit em português, como no histórico. Código e comentários em inglês. Testes unitários não têm tags de bloco vinculadas: use verificação por classe (`instanceof DoorBlock`) quando um teste precisar distinguir blocos.
