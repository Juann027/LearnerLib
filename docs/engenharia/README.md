# Engenharia de desempenho do LearnerLib

Programa de engenharia iniciado em 12/12/2026 sobre o LearnerLib 2.1.7 (mod `chunkobservatory`,
Minecraft 1.21.1, NeoForge 21.1.267, Java 21). Cada documento separa o que foi **medido** (com
comando, commit e ambiente), o que foi **estimado** e o que é **teórico**.

| Documento | Conteúdo |
|---|---|
| [ESTADO_E_AMBIENTE.md](ESTADO_E_AMBIENTE.md) | Situação da 2.2.0, investigação do 403, o que roda em cada ambiente |
| [ARQUITETURA.md](ARQUITETURA.md) | Mapa do agendador, cognição, movimento, busca de rotas, visão e memória |
| [METODOLOGIA.md](METODOLOGIA.md) | Infraestrutura de benchmark, métricas, estatística e comparação pareada |
| [LINHA_DE_BASE_2_1_7.md](LINHA_DE_BASE_2_1_7.md) | Números verificados da 2.1.7 no CI |
| [RESULTADOS_NAVEGACAO.md](RESULTADOS_NAVEGACAO.md) | Otimizações medidas, decisões e perfil atual |

Os resultados brutos de cada execução ficam nos logs e artefatos do workflow `CI` e do workflow
`Compare` no GitHub Actions. As tabelas destes documentos citam o run de origem.
