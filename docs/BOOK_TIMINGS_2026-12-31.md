# Книги, где текст не звучит в аудио: разбор на 2026-12-31

Проверка таймингов ([EVALS.md](EVALS.md)) прошла по 1167 книгам, выровненным локально: 5082 главы, дефект у 42 книг, все 42 помечены
опубликованными. Причины ниже определены по тексту и таймингам, **аудио не прослушивалось**. Что именно сейчас отдаёт прод, не сверялось: у
«Kobziarz» публикация может быть уже отвязана после обновления каталога 25 декабря. 387 книг, выровненных в AWS, не проверялись.

## 1. Потерян текст, который читатель ждёт: исправлять первыми

Подсветка проскакивает большой кусок самой книги или почти весь текст не озвучен.

| Книга | Глава | Слов подряд без озвучки | Что видно |
| --- | --- | --- | --- |
| `wl-szewczenko-kobziarz-d5392665` | 1 | 10132 из 10219 | аудио около 98 с, в тексте весь сборник |
| `wl-alcott-male-kobietki-540184fa` | 13 | 5883 из 8706 | в главу 13 попал текст предыдущей главы |
| `wl-tkaczyszyn-dycki-kamien-pelen-pokarmu-35e22ce2` | 5 глав | до 2761 | в каждой озвучена малая часть текста |
| `wl-podroze-beniamina-trzeciego-297a64e7` | 1 | 2703 из 27830 | пропуск в середине, на 2:06:11 |
| `wl-homer-iliada-7cefd515` | 3 | 2612 из 5295 | почти сразу после начала главы, похоже на перечень кораблей |
| `wl-keff-snajper-poemat-bez-dedykacji-daaccaa9` | 1 | 724 из 811 | озвучено начало |
| `wl-makuszynski-awantura-o-basie-97c9b495` | 2 | 383 из 2893 | пропуск ближе к концу, на 21:10 |
| `wl-nie-boska-komedia-a5700ba6` | 6 | 213 из 3544 | пропуск в середине, на 16:48 |
| `wl-tuwim-rzepka-63d410d8` | 1 | 142 из 442 | текст повторов |
| `wl-boy-swietoszek-a7b53e88` | 45 | 52 из 136 | короткая сцена, половина слов без времени |
| `wl-arystofanes-chmury-25ca10a9` | 19 | 41 из 110 | короткая сцена, больше половины слов |
| `wl-bajki-i-przypowiesci-lew-i-zwierzeta-3c7721a8` | 1 | 16 из 89 | короткая басня, больше половины слов |

Что делать: прослушать место пропуска, найти правильный текст главы и выровнять книгу заново. Если озвучки этого куска нет, вырезать его из текста.

## 2. Диктор не читает предисловие, примечание или послесловие

Сама книга, судя по таймингам, совпадает; лишний текст стоит до или после неё.

- **В начале:** `wl-platon-uczta-e1bbebd6` (9572 слова), `wl-spowiedz-dzieciecia-wieku-a3df7b75` (6078, вся глава 1), `wl-don-kichot-z-la-manchy-05c06d7f` (3973),
  `wl-krol-edyp-c8c8b641` (3564), `wl-piesn-o-rolandzie-3078ead1` (1552), `wl-balzac-komedia-ludzka-jaszczur-9189332f` (1343),
  `wl-balzac-komedia-ludzka-kobieta-trzydziestoletnia-0a4507fa` (1211), `wl-balzac-komedia-ludzka-kobieta-porzucona-23de6ad8` (646),
  `wl-wspomnienia-niebieskiego-mundurka-ba3f43a9` (417), `wl-ksiega-dzungli-b30a21f0` (327), `wl-dostojewski-wspomnienia-z-martwego-domu-718e3942` (глава 24, 119).
- **В конце:** `wl-buda-o-przytulku-skarb-matki-6f9f7467` (281), `wl-wydro-sobotka-c259908d` (279), `wl-buda-o-nazwie-wsi-boguchwala-zapadla-karczma-3e25a04e` (195),
  `wl-ciesla-o-leczeniu-padaczki-2de7519a` (192), `wl-buda-czemu-w-studni-woda-dudni-a8c52d80` (187), `wl-maria-powiesc-ukrainska-9afb58b2` (глава 2, 169),
  `wl-matys-co-nigdy-prawda-nie-bylo-ani-nie-bedzie-3798ecde` (135), `wl-kucharczyk-jak-modlitwa-ochrania-przed-zlodziejami-a701ed32` (131),
  `wl-sroczynska-lasowiackie-serce-e19a782d` (107).

Что делать: можно оставить как есть. Лучше исключить неозвученный кусок при подготовке текста, это одно общее правило, а не двадцать ручных правок.

## 3. Колядки

Поют не весь текст или поют иначе: `wl-pojdzmy-wszyscy-do-stajenki-61290e71`, `wl-w-zlobie-lezy-7169fc9c`, `wl-lulajze-jezuniu-453e1aa5`,
`wl-jezus-malusienki-da38d43d`, `wl-mizerna-cicha-ce5889bc`, `wl-aniol-pasterzom-mowil-e30e1f88`, `wl-oj-maluski-maluski-e23c80fe`,
`wl-przybiezeli-do-betleem-5e88230c`, `wl-gdy-sie-chrystus-rodzi-98caf714`, `wl-hej-w-dzien-narodzenia-d2c2b683`.

Что делать: пение этому выравниванию не подходит. Предложение: снять колядки с публикации или показывать их без пословной подсветки.
