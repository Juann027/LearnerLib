# Estratégia de integração

O projeto mantém o código do observatório fornecido e implementa separadamente agendamento, armazenamento, busca e controle de movimento. Nenhum código, asset ou configuração dos candidatos entra no JAR. O agente consumidor fornece suas regras, ações e adaptadores de animação pelo Java. Os exemplos usam apenas estruturas do próprio mod e do ambiente NeoForge.

Um adaptador futuro para GeckoLib deve permanecer do lado cliente do consumidor. Ele deve receber estados de movimento e disparos de animação vindos do servidor. O cálculo de pose e os ossos nunca devem dirigir simultaneamente a posição física em dois lados. Um adaptador direto exigirá teste com a versão alvo e confirmação de licenças de todo material distribuído.
