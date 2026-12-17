# Skalowanie

[English version](scaling_en.md) · Powiązane: [deployment.md](../deployment.md),
[zapora aplikacyjna i limity](../waf/waf_pl.md), [ADR](../adr/)

System jest zwymiarowany dla małego sklepu internetowego: najwyżej kilkadziesiąt tysięcy
produktów, tysiące zdarzeń klientów na minutę, odczyty cen z backendu sklepu. Każdy element
dobrano tak, żeby mógł rosnąć bez przeprojektowania przepływu danych: część rośnie sama, część
po zmianie jednego parametru, a kilka wymaga zmiany w budowie. Ten dokument opisuje każde
wąskie gardło, jak poznać, że się zbliża, i co wtedy zmienić.

## Spis treści

- [Przepływ danych i co skaluje się samo](#przepływ-danych-i-co-skaluje-się-samo)
- [Wąskie gardła, w kolejności, w jakiej się pojawią](#wąskie-gardła-w-kolejności-w-jakiej-się-pojawią)
- [Sygnały, że limit jest blisko](#sygnały-że-limit-jest-blisko)
- [Krok 1: tylko parametry](#krok-1-tylko-parametry)
- [Krok 2: zmiany w budowie](#krok-2-zmiany-w-budowie)
- [Przykład: 10 milionów zapytań na minutę](#przykład-10-milionów-zapytań-na-minutę)
- [Najpierw zmierz, potem zmieniaj](#najpierw-zmierz-potem-zmieniaj)

## Przepływ danych i co skaluje się samo

```
sklep ─HTTPS─> ALB + WAF ─> API (EC2) ─> Kinesis ─> Lambda demand-counter ─> DynamoDB
                               │                                               ▲
                               └── odczyty cen ────────────────────────────────┤
                                                  Lambda pricing (co minutę) ──┘
```

| Element | Dziś | Skaluje się sam? |
|---|---|---|
| Application Load Balancer | jeden, we wszystkich domyślnych podsieciach | Tak, AWS dokłada pojemność razem z ruchem |
| AWS WAF | działa wewnątrz load balancera | Tak |
| Cognito (tokeny) | client credentials, token ważny godzinę i trzymany w pamięci klienta | Tak; klient pobiera jeden token na godzinę, nie na zapytanie |
| API | jedna instancja EC2 (`ApiInstanceType`, domyślnie `t3.small`) | **Nie** |
| Strumień Kinesis | provisioned, `ShardCount` 1 | **Nie**, jeden parametr |
| Lambda demand-counter | 1 równoległe wywołanie na shard, paczki po 100 | Rośnie razem z liczbą shardów |
| Tabele DynamoDB | on-demand | Tak, poza jednym bardzo gorącym rekordem (niżej) |
| Lambda pricing | raz na minutę, wszystkie produkty w jednym przebiegu | Do pewnej granicy |
| Firehose, S3, Athena | zarządzane | Tak |

## Wąskie gardła, w kolejności, w jakiej się pojawią

1. **Instancja API.** Jedna instancja w jednej strefie dostępności. Jest bezstanowa (JWT, bez
   sesji) z jednym wyjątkiem: limit na klienta trzyma swoje "wiadra" w pamięci, więc dwie
   instancje liczyłyby każda osobno.
2. **Limity zapytań.** Celowo to pierwsza rzecz, na którą trafia nagły skok: 600 zapytań na
   minutę na klienta (burst 100) w API i 3000 zapytań na adres w 5 minut w WAF. Sklep, który
   wysyła wszystkie zdarzenia z jednego adresu backendu, dojdzie do limitu WAF przy 10
   zapytaniach na sekundę, czyli do 5000 zdarzeń na sekundę w paczkach po 500.
3. **Shard Kinesis.** Jeden shard przyjmuje 1000 rekordów albo 1 MB na sekundę. Każde
   zdarzenie to jeden rekord, więc strumień przyjmie ok. 60 000 zdarzeń na minutę. Powyżej
   `PutRecords` zwraca `ProvisionedThroughputExceededException`; API ponawia trzy razy, a
   potem odpowiada `503` dla odrzuconych zdarzeń, które sklep wysyła ponownie.
4. **Przepustowość demand-counter.** Jedno wywołanie na shard przetwarza paczkę zdarzenie po
   zdarzeniu, jedna transakcja DynamoDB na zdarzenie (znacznik deduplikacji plus licznik).
   Przepustowość na shard ogranicza czas trwania transakcji.
5. **Gorący produkt w DynamoDB.** Popyt liczony jest w jednym rekordzie na produkt i minutę.
   Jeden rekord leży w jednej partycji, która przyjmie najwyżej 1000 jednostek zapisu na
   sekundę, a zapis transakcyjny kosztuje podwójnie. Jeden produkt kończy się więc na kilkuset
   zdarzeniach na sekundę, niezależnie od tego, ile przyjęłaby cała tabela.
6. **Przebieg pricing.** Jedno wywołanie co minutę czyta wszystkie produkty (scan), dla każdego
   pyta o popyt i zapisuje zmienione ceny. Czas rośnie z liczbą produktów; funkcja ma 60
   sekund.
7. **Lista produktów.** `GET /products` czyta całą tabelę. Dobre dla katalogu kilkuset
   produktów, wolne i drogie dla setek tysięcy.

## Sygnały, że limit jest blisko

Wszystkie są już na dashboardzie albo w alarmach:

| Sygnał | Gdzie | Oznacza |
|---|---|---|
| CPU instancji API, `TargetResponseTime` load balancera | dashboard | limitem jest instancja |
| `429` z WAF albo API, `Rate limit exceeded` w logu API | dashboard, [dokument WAF](../waf/waf_pl.md) | klient uderza w limity: podnieś je dla niego albo rozdziel jego ruch |
| ponowienia `ProvisionedThroughputExceeded` w logu API, odpowiedzi `503` | log API | shard Kinesis jest pełny |
| rosnący `IteratorAge` demand-counter (alarm `demand-counter-lag`) | alarm, dashboard | Lambda nie nadąża za strumieniem |
| `ThrottledRequests` w DynamoDB | CloudWatch, metryki DynamoDB | gorący rekord albo partycja |
| czas przebiegu pricing blisko 60 s | linia logu `Pricing run finished` | przebieg co minutę trzeba podzielić |

## Krok 1: tylko parametry

Bez zmian w kodzie, jeden deploy na zmianę:

| Zmiana | Jak | Efekt |
|---|---|---|
| Większa instancja API | `ApiInstanceType` w `infra/stack.yaml` (dopisać rozmiary `c7g`/`m7i` do dozwolonych) | więcej zapytań na sekundę przy tej samej budowie |
| Więcej shardów | `ShardCount` w `infra/environments.json` | +1000 zdarzeń na sekundę na shard; demand-counter dostaje jedno równoległe wywołanie więcej na shard |
| Strumień on-demand | `StreamMode: ON_DEMAND` zamiast `PROVISIONED` | Kinesis dopasowuje się do ruchu bez wybierania liczby shardów |
| Równoległe przetwarzanie w shardzie | `ParallelizationFactor` (do 10) w event source mapping | do 10 równoległych wywołań demand-counter na shard, kolejność zachowana per produkt (klucz partycji) |
| Większe paczki | `BatchSize`, `MaximumBatchingWindowInSeconds` | mniej wywołań dla tych samych zdarzeń |
| Limity zapytań | `WafRequestsPerIpPer5Minutes`, `app.rate-limit` | dopasowanie do uzgodnionego szczytu każdego sklepu |

## Krok 2: zmiany w budowie

Gdy parametry nie wystarczą:

1. **Cache odczytów cen.** Cena produktu zmienia się najwyżej raz na minutę (cooldown), więc
   odczyty można trzymać w cache przez kilka sekund bez ryzyka długiej nieaktualności: cache w
   procesie API (kilka sekund) albo CloudFront przed `GET /products/*` z krótkim TTL i
   nagłówkiem `Authorization` w polityce klucza cache. W większości sklepów odczyty to
   większość ruchu, więc to zdejmuje większość obciążenia z API i DynamoDB.
2. **Kilka instancji API.** Auto Scaling group w dwóch strefach dostępności za tym samym
   target group (albo ECS na Fargate), skalowanie po `RequestCountPerTarget` albo CPU. Razem z
   tym: "wiadra" limitu na klienta przechodzą do wspólnego magazynu (warunkowe zapisy DynamoDB
   albo ElastiCache), deploy podmienia instancje po kolei zamiast restartować jedną, a sonda
   sprawdza load balancer zamiast adresu instancji. To przy okazji usuwa pojedynczy punkt
   awarii.
3. **Agregacja przed zapisem.** demand-counter sumuje zdarzenia paczki per produkt i minuta w
   pamięci i zapisuje jedną aktualizację licznika na produkt na paczkę zamiast jednej na
   zdarzenie; znaczniki deduplikacji zostają per zdarzenie, ale wychodzą z transakcji. To
   zmniejsza liczbę zapisów do gorących rekordów tyle razy, ile zdarzeń ma paczka.
4. **Rozbicie zapisów gorących produktów.** Liczenie produktu w N rekordach (`p-001#0` ..
   `p-001#9`, losowany przy każdym zapisie), a przebieg pricing je sumuje. Limit zapisu na
   produkt rośnie N razy.
5. **Podział przebiegu pricing.** Rozdzielenie po kategoriach albo zakresach produktów:
   funkcja z harmonogramu wysyła po jednej wiadomości na fragment do SQS (albo uruchamia Step
   Functions Distributed Map), a workery wyceniają swoje fragmenty równolegle. Każdy fragment
   używa tych samych reguł.
6. **Lista produktów.** Stronicowanie w API i globalny indeks pomocniczy po kategorii, żeby
   strona była zapytaniem (query), a nie skanem.
7. **Limity konta.** Współbieżność Lambd (domyślnie 1000 na region), liczba shardów Kinesis na
   konto i limity zapytań do usług AWS podnosi się wnioskiem o zwiększenie limitu (quota
   request); warto zaplanować je przed znanym szczytem.

## Przykład: 10 milionów zapytań na minutę

To ok. 167 000 zapytań na sekundę. Pierwsze pytanie brzmi: jakie to zapytania?

- **Zdarzenia.** API przyjmuje do 500 zdarzeń w jednym zapytaniu. 10 milionów zdarzeń na
  minutę z backendów sklepów to ok. 20 000 zapytań na minutę, które obsłuży jedna większa
  instancja; strumień potrzebuje ok. 170 shardów (albo trybu on-demand), a licznik potrzebuje
  agregacji per paczka (krok 2.3) i rozbicia zapisów dla najpopularniejszych produktów (2.4).
- **Odczyty cen.** Obsłużone z cache (2.1), prawie żaden nie dociera do API ani DynamoDB;
  reszta rozkłada się na Auto Scaling group (2.2).
- **Brzeg.** Load balancer i WAF skalują się same; limit WAF na adres ustawia się per sklep,
  AWS Shield Standard pochłania ataki sieciowe, a Shield Advanced dochodzi, jeśli API zostaje
  otwarte na cały internet.
- **Wycena.** Bez zmian per produkt; przy dużym katalogu przebieg jest dzielony (2.5).

Przepływ danych się nie zmienia: te same zdarzenia, ten sam strumień, te same reguły. Zmienia
się tylko liczba kopii każdej części i dochodzą dwa cache.

## Najpierw zmierz, potem zmieniaj

Przed którąkolwiek z tych zmian zmierz prawdziwy limit testem obciążeniowym na `np` (np. k6
albo Gatling z instancji EC2 w tym samym regionie, z podniesionym limitem WAF dla jej adresu),
obserwuj sygnały z tabeli wyżej i zmieniaj tylko tę część, która nasyca się pierwsza.
