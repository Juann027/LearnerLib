Execuções de perseguição com instrumentação temporária (não versionada no código) para atribuir custo.
OBS_SPLIT tick,agents,update_ns,decisions,advance_ns,steps[,evals,eval_ns[,clears,clear_ns,pathtypes,pathtype_ns]]
- split-baseline.csv: 2.1.7 com o mesmo patch de divisão update/advance.
- split-candidate.csv: e34224d (memo ligado), divisão update/advance.
- split-candidate2.csv: e34224d + contador de avaliações de TerrainModel.
- split-candidate3.csv: e34224d + contadores de avaliações, bodyClear e getBlockPathType.
- split-nomemo.csv: igual a candidate3 com o memo desligado.
As chamadas a System.nanoTime adicionam custo próprio; use os valores para comparação relativa entre execuções com a mesma instrumentação.
