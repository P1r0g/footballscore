# FootballScore. Отчёт к зачёту 18 декабря 2026 года

## Рефакторинг CI/CD 20 декабря 2026 года

Актуальные точки запуска описаны в [README](../README.md). Исторические результаты ниже относятся к предыдущей реализации.

- `compose.yml` управляет приложением, `compose.jenkins.yml` запускает Jenkins и Git. `compose.local.yml` остаётся дополнением к `compose.yml` для IDE. Имена проектов, тома, сети, порты и проверки готовности сохранены.
- Jenkins выполняет `clean verify` один раз. Стадия `runtime-ci` упаковывает полученные JAR. Стадия `runtime-local` собирает Maven внутри Docker для автономного запуска. Java 21 и Maven не нужны на хосте.
- Теги Java-образов в CI содержат номер сборки и короткий Git SHA. Для автономной сборки используется `local`. Хранится до 15 сборок Jenkins. Образы автоматически не удаляются.
- Validate предшествует остановке приложения. В `LOW_MEMORY_MODE` сохраняется список ранее работавших сервисов для попытки их восстановления при ошибке до Deploy. В обычном режиме предыдущие контейнеры работают до Deploy.
- Deploy ждёт готовности через `up -d --no-build --wait --wait-timeout 240`. Health Check проверяет Gateway, Keycloak, защищённый REST, Grafana и Prometheus. Полный OAuth2-вход проверяется отдельным сценарием.
- Java на хосте не используется. Jenkins сохраняет Java 21, Maven, постоянный кэш, Docker socket, локальный Git, ручной запуск и Poll SCM. Для разрешения имени хоста Testcontainers на Linux добавлена запись `host-gateway`. Первый запуск после мастера остаётся ручным.

Проверки новой конфигурации проводятся отдельно от исторических прогонов. До коммита Jenkins получает прежнюю ревизию, поэтому полный Pipeline проверяется после локального коммита.

### Результаты рефакторинга до коммита

| Проверка | Результат |
| --- | --- |
| Валидация Compose | Выполнена для Jenkins, приложения, CI-тегов и наложения IDE. С пустыми обязательными переменными конфигурация ожидаемо отклонена. |
| Совместимость конфигурации | Сравнение с HEAD подтвердило сохранение имён проектов, сервисов, сетей, томов, портов, лимитов памяти, healthcheck и depends_on. |
| Скрипты PowerShell | Все три изменённых скрипта прошли синтаксическую проверку в PowerShell 7. |
| Docker Engine и ресурсы | Docker Desktop доступен при проверке с разрешением. Выделено около 3,75 ГиБ памяти, свободно около 1,69 ГиБ ОЗУ хоста, на C: 11,4 ГиБ, на D: 202,3 ГиБ. Полная сборка отложена. |
| Сборка, тесты, Testcontainers, JUnit, Docker Build, Deploy и Health Check | Требуется прогон после коммита |
| Автоматический и ручной запуск, Poll SCM, LOW_MEMORY_MODE, рестарт, сохранение данных | Требуются проверки после коммита |
| Автономная сборка и совместимость Linux Engine | Требуют отдельного прогона |

## Исторический отчёт

Рабочая ветка — `exam-containerization`, `HEAD` на момент повторной проверки — `0dd0212`. Первоначальные прогоны выполнены в проектах `footballscore-exam-check` и `footballscore-jenkins-check`. Для повторных проверок на том же компьютере использованы `footballscore-exam-verify` и `footballscore-jenkins-verify` с отдельными контейнерами, сетями и томами.

## Архитектура

| Сервис | Назначение |
| --- | --- |
| `gateway-service` | Веб-интерфейс и OAuth2-вход. Redis хранит сессии, TokenRelay передаёт JWT в REST. |
| `demo-rest` | REST и GraphQL для команд и матчей. PostgreSQL хранит данные и outbox, RabbitMQ получает события. Сервис обращается к аудиту через Toxiproxy. |
| `audit-service` | Принимает события RabbitMQ, хранит их в отдельном PostgreSQL. Для чтения аудита нужен сервисный JWT с `aud=audit-service` и ролью `audit.read`. |
| `grpc-analytics-server` | Считает лидера и разницу мячей по gRPC на порту 9090 внутри сети. |
| `grpc-enrichment-client` | Принимает события гола, вызывает gRPC и публикует `match.enriched`. |
| `notification-service` | Принимает события RabbitMQ и доставляет уведомления WebSocket-клиентам. |

Корневой Maven-агрегатор собирает три контрактных модуля и шесть приложений в порядке зависимостей. HTTP, AMQP, gRPC, БД и форматы событий сохраняются.

## Файлы

| Файл | Действие и причина |
| --- | --- |
| `Dockerfile`, `.dockerignore` | Добавлены. Maven собирает весь реактор, `MODULE` выбирает один исполняемый JAR для лёгкого runtime на Java 21. Правила исключают секреты, историю Git, артефакты и локальные логи из контекста. |
| `.gitattributes`, `.gitignore`, `.env.example` | Добавлены атрибуты строк и шаблон переменных. Git игнорирует `.env`, `.exam-*`, `runtime-logs`, `runtime-controls`, `evidence` и каталоги сборки `target`. |
| `compose.yml` | Переработан для запуска приложения и инфраструктуры. Привязка RabbitMQ к прежнему внешнему тому заменена томом проекта и стабильным именем узла. |
| `compose.local.yml`, `infra/prometheus/prometheus.local.yml`, `infra/toxiproxy/proxies.local.json` | Добавлены настройки для запуска Java на Windows с прежними портами. |
| `infra/Dockerfile`, `infra/keycloak/footballscore-realm.json` | Добавлены образы инфраструктуры с конфигурацией внутри и автоматический импорт демонстрационного realm. |
| `infra/prometheus/prometheus.yml`, `infra/toxiproxy/proxies.json` | Вместо адресов процессов на Windows используются DNS-имена Compose. Prometheus собирает метрики шести приложений. |
| `demo-rest/src/main/resources/application.properties`, `audit-service/src/main/resources/application.yml` | Добавлены переменные для публичного issuer и внутреннего URL для JWK и выпуска сервисного токена. |
| `gateway-service/src/main/java/edu/rutmiit/enterprise/gateway/DockerOidcConfig.java` | Добавлена регистрация Docker-профиля с отдельными URI для браузера, токена, UserInfo и JWK. ID token проверяется по публичному issuer. |
| `pom.xml` и `src/main/resources/application.yml` в `grpc-analytics-server`, `grpc-enrichment-client`, `notification-service` | Добавлены Micrometer Prometheus и публикация метрик. У gRPC-клиента адрес аналитики задаётся переменной. |
| `compose.jenkins.yml`, `infra/jenkins/Dockerfile`, `infra/jenkins/plugins.txt`, `infra/jenkins/footballscore.groovy`, `Jenkinsfile` | Добавлен отдельный Jenkins, плагины, локальный источник Git, создание задания, Pipeline и запуск после старта Jenkins. |
| `scripts/open-football-session.ps1`, `scripts/messaging-functions.ps1`, `scripts/verify-exam.ps1` | Помощник входа принимает отдельный порт Keycloak. Старые проверки AMQP принимают учётную запись RabbitMQ из окружения. Новый сценарий проверяет авторизацию, матч, уведомления, Tempo, Loki, Prometheus и Grafana. |
| `README.md`, `docs/EXAM_REPORT.md` | Добавлены инструкция и отчёт с проверками. |

## Что объяснить в Docker Compose

- `name` задаёт имя проекта. `-p` переопределяет его. Именованные тома получают префикс проекта. `build.context` передаёт файлы сборщику, `build.args.MODULE` выбирает JAR, `build.target` выбирает стадию образа инфраструктуры, `image` даёт итоговому образу локальный тег с именем проекта.
- Якоря YAML объединяют повторяющиеся настройки Java, RabbitMQ, OIDC и наблюдаемости. Spring читает параметры из переменных окружения. Синтаксис `${VAR:-default}` задаёт значение по умолчанию, `${VAR:?message}` останавливает запуск без обязательной переменной, `$$` передаёт символ `$` команде внутри контейнера.
- `ports` указывает адрес Windows, порт Windows и порт контейнера. Внешние порты привязаны к loopback. У внутренних БД, Redis и gRPC нет опубликованных портов в основном файле. Сервисы одной сети Compose доступны по DNS-имени, например `postgres:5432`.
- `healthcheck` проверяет Actuator, доступность HTTP realm, Redis, RabbitMQ, PostgreSQL и Grafana. `interval`, `timeout` и `retries` задают частоту, предел времени попытки и порог сбоя. `depends_on` с `service_healthy` ждёт готовности зависимости, а с `service_started` ждёт запуска процесса. `restart: unless-stopped` восстанавливает контейнеры после сбоев с учётом ручной остановки. Java запускается от UID 10001, `mem_limit` ограничивает память контейнера.
- Секреты поступают из локального `.env`. В realm есть `demo-editor`, `demo-reader`, клиент BFF и сервисный клиент для аудита. Keycloak публикует issuer `http://localhost:28085/realms/footballscore`. Gateway направляет браузер туда же, а серверные HTTP-запросы идут к `keycloak:8080`. REST и аудит используют внутренние JWK и проверяют публичный issuer и собственные audience.
- Конфигурации Prometheus, Grafana, Loki, Tempo, Alloy, Toxiproxy и OTEL входят в образы. Три наблюдаемых HTTP-сервиса пишут ECS JSON в том `app_logs`. Alloy читает его в режиме read-only, хранит позиции в своём томе и отправляет записи в Loki. Трассы идут через OTLP HTTP в Collector, затем по OTLP gRPC в Tempo. Prometheus опрашивает Actuator внутри Compose и отправляет срабатывания в Alertmanager.
- В Compose Jenkins постоянный `jenkins_home` хранит настройки, историю и Maven-кэш. По умолчанию Git читает основной `./.git`, смонтированный только для чтения. `git-source` запускает бинарник `git-daemon` напрямую в foreground под `init: true`. `git ls-remote --exit-code` проверяет доступность `HEAD` через Git-протокол. Jenkins стартует после статуса `healthy` у `git-source`. Порты Git и Docker API не публикуются. Jenkins работает с Unix-сокетом Docker, поэтому задания получают широкие полномочия и должны быть доверенными.

## Что объяснить в Jenkinsfile

| Блок | Что делает |
| --- | --- |
| `agent any` | Выделяет исполнитель и рабочий каталог. В учебной конфигурации это встроенный исполнитель Jenkins. |
| `options` | Пропускает неявный checkout, ставит новые запуски в очередь, прекращает прерванное выполнение при рестарте, добавляет время в лог и ограничивает сборку 35 минутами. |
| `triggers` | `pollSCM('H/2 * * * *')` проверяет коммиты примерно раз в две минуты. `H` распределяет время по имени задания. |
| Checkout | `checkout scm` берёт настроенный репозиторий и ветку. Declarative Pipeline регистрирует этот SCM для следующих опросов. |
| Validate | Проверяет Compose, наличие файлов, переменные и Docker Engine. |
| Stop Previous Deployment | Опционально останавливает ранее работавшие сервисы приложения. |
| Build & Test | `mvn clean verify` компилирует, тестирует, пакетирует, публикует JUnit, включая Surefire и Failsafe. |
| Build Docker Images | Упаковывает готовые JAR без Maven в стадии `runtime-ci`. |
| Deploy | `up -d --no-build --wait --wait-timeout 240` обновляет контейнеры и ждёт готовности. |
| Health Check | Проверяет Gateway, Keycloak, REST, Grafana, Prometheus. |
| `post` | Пишет итоговое сообщение отдельно для успеха и для ошибки или прерывания. |

**Build Now** создаёт ручной запуск. SCM Polling сравнивает Git-ревизии и запускает задание при изменении ветки. Хук `init.groovy.d` при каждом старте настроенного Jenkins планирует сборку с причиной `Jenkins startup`. Первый запуск после мастера можно сделать вручную.

Перезапуск контейнера заново запускает процесс из уже выбранного образа. Пересборка образа создаёт новую версию из исходников и Dockerfile. Повторный Pipeline заново получает ревизию, компилирует код, выполняет тесты, собирает образы, развёртывает и проверяет контейнеры.

## Первоначальные проверки

| Проверка | Фактический результат |
| --- | --- |
| Синтаксис Compose | `docker compose config --quiet` прошёл для приложения, Jenkins и объединённого варианта разработки. |
| Сборка и пустые тома | `docker compose -p footballscore-exam-check up -d --build --wait --wait-timeout 240` собрал шесть Java-образов и образы инфраструктуры. Все шесть Java-сервисов прошли Actuator healthcheck. Keycloak импортировал realm в новый том. |
| Maven и Testcontainers | В успешных сборках Jenkins №3, №5, №6 и №7 компиляция и тесты реактора прошли. В каждой выполнено 17 тестов, 0 ошибок, 0 падений, 0 пропусков. PostgreSQL и RabbitMQ запущены Testcontainers через Docker Desktop. |
| Вход, JWT и REST | `demo-editor` и `demo-reader` вошли через Gateway. Чтение команд вернуло 200, доступ читателя к аудиту вернул 403, REST без токена вернул 401. Сервисный токен содержит публичный issuer, `aud=audit-service` и `audit.read`. Аудит по внутреннему маршруту через Toxiproxy вернул 200. |
| События и gRPC | Сквозная проверка создала матч №2, засчитала гол и получила `match.enriched` по WebSocket. Это подтверждает путь REST → RabbitMQ → gRPC → RabbitMQ → уведомления. |
| Наблюдаемость | Шесть целей Prometheus в состоянии UP. Через Grafana API проверены три datasource, два дашборда и счётчики успешных запросов аудита. Tempo вернул пять связанных HTTP spans, trace ID `57ffde65a1ab4164894da67e51367be2`. Loki нашёл этот запрос в трёх потоках логов. |
| Правила Prometheus | `promtool check config /etc/prometheus/prometheus.yml` подтвердил два файла правил. `promtool test rules /etc/prometheus/alerts-test.yml` завершился `SUCCESS`. |
| Старт Jenkins | Jenkins с включённой аутентификацией загрузил Pipeline из проверочного репозитория `.exam-scm`. Сборки №3 и №5 запустились с причиной `Jenkins startup` и завершились `SUCCESS` после Docker Build, Deploy и Health Check. |
| SCM Polling | Jenkins обнаружил в локальном Git коммит `c028dc1` с изменением Java-файла. Сборка №6 с причиной `Started by an SCM change` завершилась `SUCCESS`. У `demo-rest` образ изменился с `851c1f3e7b0a` на `a8c42685ed6c`, а ID контейнера — с `676be9bdbe0f` на `5b4492c854e1`. |
| Ручной повтор | Ручная сборка №7 через Build Now завершилась `SUCCESS`. Она повторно выполнила 17 тестов без пропусков, Docker Build, Deploy и Health Check. После Deploy контроллер продолжал отвечать. |
| Сохранение записи | После Deploy и после отдельного `up -d --force-recreate --no-build --wait` скрипт `verify-exam.ps1 -ExistingMatchId 2` нашёл матч со счётом 1:0. ID контейнера PostgreSQL сменился с `0a9eeccc1833` на `9d7a0c809a55`. Вход через Keycloak после пересоздания также работал. |
| Повтор сквозной проверки | После полного пересоздания матч №3 дошёл до WebSocket, Tempo подтвердил пять spans (`1d1e23a0f28749e290ce53f16e164666`), Grafana снова получила счётчики REST и аудита, Loki нашёл запрос в трёх потоках. |

### Архив запусков Jenkins `footballscore-jenkins-check`

| Сборка | Результат | Подтверждение из журнала |
| --- | --- | --- |
| №1 | `ABORTED` | Ручной запуск прервали на Test после зависания Docker Engine при работе Testcontainers. |
| №2 | `FAILURE` | Запуск после старта Jenkins дошёл до Test. После остановки контроллера возобновление завершилось ошибкой `Cannot resume build -- was not cleanly saved when Jenkins shut down`. |
| №3 | `SUCCESS` | `Jenkins startup`, ревизия `6081d8a`, 17 тестов, Docker Build, Deploy и Health Check. |
| №4 | Итоговый статус отсутствует | На Test PostgreSQL из Testcontainers оказался недоступен. В журнале `UnknownHostException: host.docker.internal`. |
| №5 | `SUCCESS` | `Jenkins startup`, ревизия `6081d8a`, 17 тестов, Docker Build, Deploy и Health Check. |
| №6 | `SUCCESS` | `Started by an SCM change`, ревизия `c028dc1`, 17 тестов, Docker Build, Deploy и Health Check. |
| №7 | `SUCCESS` | Ручной Build Now, ревизия `c028dc1`, 17 тестов, Docker Build, Deploy и Health Check. |

В журнале первоначального стека также встречались тайм-ауты аудита. После восстановления Docker прошёл авторизованный запрос через Toxiproxy, затем сквозной сценарий с Tempo и Loki. Образ Git-сервиса содержит отдельный пакет Alpine `git-daemon`. Jenkins-образ содержит Buildx для сборки через Compose.

## Повторная проверка Git и Jenkins

В старой конфигурации `git` был PID 1 и запускал `git-daemon` дочерним процессом. Отдельный контейнер со старой командой успешно отдал ветку, а при `docker stop` воспроизвёл код `128` и `waitpid for git-daemon failed: No child process`. В исправленной конфигурации Docker init управляет процессами, а сам `git-daemon` работает в foreground. Healthcheck проверяет чтение репозитория через `git://`, Jenkins ждёт `service_healthy`.

| Проверка | Фактический результат |
| --- | --- |
| Compose | `config --quiet` завершился с кодом `0` для основного стека, варианта IDE и Jenkins. |
| Холодный запуск | В проекте `footballscore-jenkins-verify` создан новый `jenkins_home`. Compose дождался `healthy` у `git-source` перед стартом Jenkins. Страница входа Jenkins 2.580.3 ответила HTTP `200`. |
| Остановка и повторный старт Git | `docker-init` был PID 1, бинарник `git-daemon` — его прямым дочерним процессом. Остановка через `SIGTERM` дала код `143`, в журнале нет ошибки `waitpid`. После `start` healthcheck снова прошёл. |
| Основной репозиторий | Docker показал монтирование основного `footballscore/.git` в режиме только для чтения. `git ls-remote` из Jenkins до и после остановки Git получил `refs/heads/exam-containerization` → `0dd0212`. Задание использовало `git://git-source/footballscore.git`, `*/exam-containerization` и путь `Jenkinsfile`. |
| Первый ручной запуск №1 | После завершения мастера ни одной сборки не было. Ручной запрос Build Now принят с HTTP `201`. Jenkins получил `0dd0212`, итог `FAILURE` с `Jenkinsfile not found`. Файл пока существует в рабочей копии. |
| Запуск №2 после рестарта Jenkins | Архив содержит причину `Jenkins startup`. Сборка снова получила `0dd0212` и завершилась `FAILURE` с `Jenkinsfile not found`. |
| Доступность приложения при рестарте Jenkins | В отдельном проекте `footballscore-exam-verify` запущены Gateway, REST, Keycloak, Redis, PostgreSQL, RabbitMQ и Toxiproxy. Gateway вернул HTTP `200` во всех восьми запросах во время перезапуска контроллера. У семи контейнеров сохранились ID, время старта и счётчик перезапусков. |
| Файлы будущего коммита | Пробное добавление через временный индекс Git показало 14 изменённых и 18 новых файлов. В основном индексе изменений нет. Существующий Java-код, SQL-миграции и контракты не менялись. Новый Java-файл относится к настройке OIDC для Docker. |
| Docker build context | Пробная сборка подтвердила, что контекст включает `.env.example` и `Jenkinsfile` и исключает `.git`, `.env`, `.exam-scm`, `.exam-jenkins-password`, `evidence`, `runtime-logs`, `runtime-controls` и `target`. |

## Ограничения

- Это локальный учебный контур. Keycloak работает в `start-dev` с H2 и импортом при пустой базе. URL Keycloak и Gateway рассчитаны на браузер того же компьютера.
- При запуске Jenkins и Testcontainers вместе со всем стеком Docker Desktop с 3,8 ГБ памяти проявлял задержки и ошибку Engine API. Для зачёта рекомендуется выделить Docker около 8 ГБ. Для повторных проверок на текущем компьютере временно останавливали только проверочный стек без удаления томов.
- Основной `HEAD` `0dd0212` не содержит `Jenkinsfile`. Полный Pipeline и polling по новому коммиту из основного Git можно перепроверить после коммита итоговых файлов. Успешные сборки и SCM Polling в первоначальном прогоне относятся к `.exam-scm`.
- Повторная проверка рестарта покрыла доступность Gateway и его зависимостей. Сквозной сценарий с аудитом, уведомлениями и наблюдаемостью в этом прогоне не выполнялся. Холодный запуск проверен на текущем Docker Desktop с новым томом Jenkins и локальным кэшем образов.
- `verify-exam.ps1` проверяет тип WebSocket-события `match.enriched`. При параллельной работе скрипт может зачесть событие от другого матча, поскольку не сопоставляет событие с ID созданного матча.
- Вариант работы из IDE проверен на уровне Compose-конфигурации и совместимости помощника RabbitMQ. Полный сквозной сценарий запускался с Java-сервисами в Docker.

## Чек-лист на университетском компьютере

- [ ] Docker Desktop работает в режиме Linux containers, есть доступ к реестрам образов, Maven Central и Jenkins Update Center.
- [ ] Есть локальный коммит с `Jenkinsfile` на нужной ветке, заполнен `.env`, порты свободны.
- [ ] `docker compose config --quiet` и `docker compose -f compose.jenkins.yml config --quiet` завершаются успешно.
- [ ] **Build Now** проходит до Health Check. После коммита с изменением исходника появляется причина **Started by an SCM change**.
- [ ] После `docker compose -f compose.jenkins.yml restart jenkins` появляется сборка **Jenkins startup**.
- [ ] `./scripts/verify-exam.ps1` подтверждает вход, матч, уведомления, метрики, логи и трассировку.
- [ ] После повторного успешного Deploy скрипт с `-ExistingMatchId <ID>` находит ранее созданный матч.
- [ ] `docker compose -f compose.jenkins.yml stop` и `docker compose stop` завершают демонстрацию с сохранением томов.
