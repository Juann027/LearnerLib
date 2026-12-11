# CLAUDE.md

Leia [AGENTS.md](AGENTS.md) (regras, comandos e mapa do código) e [docs/HANDOFF_2_2_0.md](docs/HANDOFF_2_2_0.md) (estado atual e próximos passos) antes de alterar algo.

Pontos que costumam causar erros:

- Os ensaios de servidor (`benchmarks/run-suite.sh`) apagam `run/world`, a menos que `KEEP_WORLD=1`. Não rode dois no mesmo diretório.
- `./gradlew test` não tem tags de bloco. Testes que dependem delas precisam ir para um ensaio de servidor.
- Uma mudança no driver de movimento exige rodar as suítes de navegação (`OBS_NAV_SUITE` = `dynamic`, vazio, `stairs`, `terrain`, `slab-safety`, `mobility`) e a de geometria, e comparar com `benchmarks/results/2.2.0/baseline-2.1.7/`.
- Uma mudança em API pública ou persistência exige `benchmarks/compat.py` contra o JAR anterior e atualização de `docs/API_SIGNATURES_*.txt`.
- Commits não devem conter identificadores de modelo.
