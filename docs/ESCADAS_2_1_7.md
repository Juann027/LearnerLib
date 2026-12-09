# Navegação por escadas retas na 2.1.7

O driver terrestre agora usa o topo do degrau como apoio para mobs de até 0,98 bloco de largura em escadas retas secas, colocadas normalmente. As transições seguem o eixo do degrau e verificam o espaço disponível. Os trechos com degraus usam pontos individuais. O planejador usa seu cache de terreno para consultar o eixo sem ler o mundo a cada avaliação da mesma transição. Durante o movimento, o driver volta a verificar o apoio.

## Pista em servidor dedicado

Foram três repetições por combinação no Minecraft 1.21.1, NeoForge 21.1.267 e Java 21. Um porco percorreu um corredor de 17 blocos em ambos os sentidos. A chegada exige distância de aproximadamente 0,63 bloco ao destino. O Observatory usa cadência de um tick na pista. Os valores são medianas de ticks de simulação.

| Percurso | Vanilla | Observatory 2.1.7 | Colisões horizontais no Observatory |
|---|---:|---:|---:|
| Subida de um degrau | 88 | 88 | 0 |
| Descida de um degrau | 89 | 91 | 0 |
| Subida de três degraus | 88 | 90 | 0 |
| Descida de três degraus | 93 | 96 | 0 |

Os dois navegadores completaram as 12 tentativas cada. No ensaio anterior de um degrau, o Observatory 2.1.6 ficou em 0/6. O ensaio da 2.1.7 percorreu o eixo leste–oeste e usou um mob estreito. Curvas, escadas invertidas, passagem por portas e mobs maiores ainda exigem cenários próprios.

Para reproduzir, use um mundo plano descartável e execute `OBS_NAV_SUITE=stairs ./gradlew -I benchmarks/navigation.gradle runServer`. Os controles usam as suítes `dynamic`, `mobility` e `slab-safety`. [CSV](ESCADAS_2_1_7.csv) · [Pista da 2.1.6](TERRENO_2_1_6.md)

Nos controles, o Observatory completou as 6 rotas com paredes inseridas, as 6 de voo e natação e as 6 que começavam ou terminavam sobre laje seca. Recusou as 6 rotas pela laje alagada. Na inserção de parede no tick 28, a mediana de reação lateral foi de 6 ticks nas duas versões. A mediana de chegada foi de 114 ticks na 2.1.6 e 116 na 2.1.7, com três tentativas por versão. O build passou e a verificação de compatibilidade confirmou 37 tipos públicos preexistentes e a leitura e gravação intercaladas do arquivo de região. [Compatibilidade](COMPATIBILIDADE_2_1_7.txt)
