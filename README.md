# FootballScore

FootballScore состоит из шести Java-сервисов. Интерфейс и вход через Keycloak доступны через Gateway. REST управляет командами и матчами, RabbitMQ доставляет события в аудит, аналитику и уведомления. Grafana показывает метрики Prometheus, логи Loki и трассировки Tempo.

## Требования и подготовка

1. Установите Git, Docker Desktop с WSL 2 и Linux containers на Windows либо Docker Engine с Compose и Buildx на Linux. PowerShell 7 нужен для дополнительных сценариев проверки. Java и Maven на хосте не требуются. Jenkins и автономная Docker-сборка используют собственные JDK 21 и Maven 3.9.11, микросервисы работают на JRE 21. Для запуска Java из IDE нужна JDK 21.
2. Для одновременного запуска приложения, мониторинга и Jenkins ориентируйтесь на 16 ГБ оперативной памяти компьютера, 8 ГБ для Docker, 4 логических процессора и 20 ГБ свободного места для образов, кэшей и томов. Это ориентиры для первой сборки с Testcontainers. Нужен доступ к реестрам образов, Maven Central и Jenkins Update Center.
3. Откройте терминал в корне обычной Git-копии с каталогом `.git`. Проверьте используемую ветку и Docker. На ноутбуке с 8 ГБ ОЗУ и небольшой VM используйте `LOW_MEMORY_MODE` при повторных сборках и контролируйте доступные ресурсы Docker.

```powershell
git branch --show-current
docker version
docker compose version
```

Jenkins читает коммиты ветки `exam-containerization`. Сохраните изменения этой ветки локальным коммитом перед первым запуском. Docker Compose v2.24.4 или новее нужен для дополнительного файла локальной разработки с `!override`.

### Переменные окружения

Скопируйте `.env.example` в `.env` и заполните все пустые значения. Например, для первого запуска с новыми томами можно сгенерировать случайные значения в PowerShell 7:

```powershell
if (Test-Path .env) { throw 'Файл .env уже существует.' }
Get-Content .env.example | ForEach-Object {
    if ($_ -match '^([A-Z_]+(?:PASSWORD|SECRET))=$') {
        $Matches[1] + '=' + [Convert]::ToHexString(
            [Security.Cryptography.RandomNumberGenerator]::GetBytes(24)).ToLowerInvariant()
    } else { $_ }
} | Set-Content -Encoding utf8 .env
```

На Linux при первом запуске используйте `cp -n .env.example .env` и заполните пустые значения в редакторе. Существующий `.env` сохраняется.

Пароли PostgreSQL, RabbitMQ, Grafana и Keycloak применяются при первичной инициализации. У существующего проекта смените данные через интерфейсы соответствующих сервисов и синхронизируйте `.env`. Keycloak импортирует realm при первом запуске с пустой базой. Для отдельной демонстрации со свежими томами выберите другое имя Compose-проекта и свободные порты.

## Compose-конфигурации

| Файл | Назначение | Проект по умолчанию |
| --- | --- | --- |
| `compose.yml` | Шесть Java-сервисов и инфраструктура | `footballscore-exam` |
| `compose.jenkins.yml` | Jenkins и локальный Git-сервер | `footballscore-jenkins` |
| `compose.local.yml` | Дополнение к `compose.yml` для IDE | `footballscore-exam-ide` при явном `-p` |

Имена проектов, сети и тома сохранены. При обновлении конфигурации Jenkins сохраните существующий `.env`.

## Первый запуск через Jenkins

```powershell
docker compose config --quiet
docker compose -f compose.jenkins.yml config --quiet
docker compose -f compose.jenkins.yml up -d
docker compose -f compose.jenkins.yml exec -T jenkins cat /var/jenkins_home/secrets/initialAdminPassword
```

Откройте http://localhost:28089. Введите одноразовый пароль из последней команды и завершите обычный мастер Jenkins. Образ уже содержит Pipeline, Git, Credentials, JUnit и Timestamper. Можно оставить предустановленный набор, пропустив дополнительные плагины в мастере. Создайте своего администратора и сохраните URL Jenkins.

Задание **FootballScore** создаётся при запуске. После первого завершения мастера откройте его, нажмите **Build Now** (или **Build with Parameters**) и проследите за **Console Output**. После первого запуска Jenkins регистрирует SCM Polling по расписанию `H/2 * * * *`. Для демонстрации создайте локальный коммит с изменением исходного файла в ветке `exam-containerization` и дождитесь сборки с причиной **Started by an SCM change**. В Git ничего отправлять не требуется. После `docker compose -f compose.jenkins.yml restart jenkins` ожидайте новую сборку с причиной **Jenkins startup**.

Для демонстрации Polling в отдельной копии можно использовать комментарий в Java-файле. Перед коммитом убедитесь, что задание смотрит именно на эту копию.

```powershell
$sourceFile = 'demo-rest/src/main/java/edu/rutmiit/demo/demorest/DemoRestApplication.java'
Add-Content -LiteralPath $sourceFile -Encoding utf8 -Value "`n// SCM polling demonstration"
git add -- $sourceFile
git commit -m 'Demonstrate Jenkins SCM polling'
```

По умолчанию локальный Git-сервис публикует только смонтированный `.git` в сети Compose Jenkins. Для другого локального репозитория укажите `JENKINS_LOCAL_GIT_DIR`. Для HTTPS или SSH можно задать `JENKINS_GIT_URL` и `JENKINS_GIT_BRANCH` перед начальной настройкой. Для закрытого репозитория добавьте credential через **Manage Jenkins → Credentials** и укажите его ID в конфигурации задания. `JENKINS_GIT_CREDENTIALS_ID` применяется при создании задания. Для SSH настройте проверку ключа хоста Git в Jenkins.

Jenkins имеет доступ к Docker Engine через Unix-сокет и запущен с UID 0 для доступа к нему. Считайте этот Jenkins административным доступом к Docker Desktop и запускайте лишь доверенные задания и коммиты. Внешний Docker API не публикуется. Исходный Git и `.env` подключены только для чтения. При сборке Jenkins передаёт контексты Docker из Linux workspace, а конфигурации сервисов уже входят в образы. Именованные тома Docker не зависят от пути workspace внутри Jenkins. Testcontainers обращается к опубликованным случайным портам через `host.docker.internal`.

## Обычный запуск и повторные сборки

```sh
docker compose -f compose.jenkins.yml up -d
```

При старте настроенного Jenkins планируется сборка FootballScore. Если контроллер уже запущен, команда сохраняет его текущее состояние. Для ручного запуска выберите **Build with Parameters**. Новый локальный коммит обнаруживается Poll SCM примерно каждые две минуты.

По умолчанию `LOW_MEMORY_MODE=false`, прежняя версия работает во время сборки и тестов. При `true` Jenkins предварительно останавливает запущенные сервисы приложения. При ошибке до Deploy Pipeline пытается запустить ранее работавшие контейнеры. После начала Deploy при сбое выводятся состояние и логи приложения. Перезапуск контроллера во время сборки прерывает Pipeline.

| Стадия Pipeline | Назначение |
| --- | --- |
| Checkout | Получение Git-ревизии, тег `<BUILD_NUMBER>-<GIT_SHA>` |
| Validate | Проверка Compose, файлов, обязательных переменных и Docker Engine |
| Stop Previous Deployment | Опциональная остановка приложения в экономном режиме |
| Build & Test | `mvn -B -ntp clean verify`, Maven-кэш и JUnit-отчёты |
| Build Docker Images | Упаковка проверенных JAR в `runtime-ci`, сборка образов инфраструктуры |
| Deploy | `up -d --no-build --wait --wait-timeout 240` в проекте приложения |
| Health Check | Контейнеры, Actuator, Gateway, discovery и OAuth2 redirect, REST (HTTP 401 без токена), Grafana, Prometheus |

Jenkins хранит до 15 сборок. Java-образы получают уникальные теги из номера сборки и первых 12 символов Git SHA. Старые образы могут занимать место в Docker, оценить использование диска можно командой `docker system df`.

## Запуск без Jenkins

```powershell
docker compose config --quiet
docker compose up -d --build
docker compose ps
```

Автономная сборка использует `runtime-local`, Maven внутри Docker и тег `local`. Тесты выполняются в CI. При переходе на автономный режим остановите Jenkins, чтобы избежать одновременного развёртывания.

Для запуска Java из IDE используйте отдельное имя проекта и поднимите только инфраструктуру с прежними портами:

```powershell
New-Item -ItemType Directory -Force runtime-logs | Out-Null
docker compose -p footballscore-exam-ide -f compose.yml -f compose.local.yml up -d --build postgres audit-postgres redis rabbitmq keycloak toxiproxy grafana otel-collector alloy alertmanager
```

Запускайте сервисы из соответствующих каталогов модулей. Передайте Java-процессам `SPRING_DATASOURCE_PASSWORD` из `POSTGRES_PASSWORD` для REST и из `AUDIT_DB_PASSWORD` для аудита. Для AMQP-клиентов задайте `SPRING_RABBITMQ_USERNAME` и `SPRING_RABBITMQ_PASSWORD` из `.env`. Передайте `BFF_CLIENT_SECRET` в Gateway и `AUDIT_CLIENT_SECRET` в REST. Gateway запускается без профиля `docker` и использует discovery Keycloak с Windows.

Для старых сценариев проверок запустите PowerShell 7 из корня проекта и задайте окружение:

```powershell
$config = Get-Content .env -Raw | ConvertFrom-StringData
$env:COMPOSE_PROJECT_NAME = 'footballscore-exam-ide'
$env:COMPOSE_FILE = 'compose.yml;compose.local.yml'
$env:RABBITMQ_USER = $config.RABBITMQ_USER
$env:RABBITMQ_PASSWORD = $config.RABBITMQ_PASSWORD
```

На Linux используйте разделитель `:` для `COMPOSE_FILE`. Перед возвращением к основному запуску сбросьте в текущем терминале `COMPOSE_FILE` и `COMPOSE_PROJECT_NAME`.

Для упражнений с отказами задайте `AUDIT_SERVICE_URL=http://127.0.0.1:18666` у REST и `FOOTBALLSCORE_DIAGNOSTICS_ENABLED=true` у аудита. Если Prometheus в Docker Desktop не видит локальные процессы Windows, задайте `MANAGEMENT_SERVER_ADDRESS=0.0.0.0` у REST, аудита и Gateway в изолированном контуре разработки.

## Проверка на зачёте

| Компонент | Адрес по умолчанию |
| --- | --- |
| FootballScore Gateway | http://localhost:28088 |
| REST API | http://localhost:28080/api/teams |
| Keycloak | http://localhost:28085 |
| Уведомления | http://localhost:28084 |
| Jenkins | http://localhost:28089 |
| Grafana | http://localhost:23000 |
| Prometheus | http://localhost:29090/targets |
| RabbitMQ Management | http://localhost:25672 |
| Audit API | http://localhost:28081 |
| gRPC Enrichment HTTP | http://localhost:28082 |
| gRPC Analytics HTTP | http://localhost:28083 |
| Alertmanager | http://localhost:29093 |
| Loki | http://localhost:23100 |
| Tempo | http://localhost:23200 |
| Toxiproxy API | http://localhost:28474 |

1. Войдите в FootballScore как `demo-editor` с `DEMO_EDITOR_PASSWORD` из `.env`. Создайте команды и матч, переведите матч в LIVE, запишите гол и откройте аудит. В отдельной вкладке уведомлений увидите события RabbitMQ и результат gRPC-аналитики. У `demo-reader` с `DEMO_READER_PASSWORD` доступно чтение команд и матчей.
2. В Grafana войдите как `admin` с `GRAFANA_ADMIN_PASSWORD`. Откройте папку **FootballScore** и дашборд **FootballScore - Audit Observability**. Выполните несколько запросов аудита, подождите 5–10 секунд и обновите дашборд. В Prometheus все шесть целей должны быть UP. В Grafana Explore выберите Loki и выполните `{service="audit-service"}`.
3. Для автоматической проверки приложения и наблюдаемости из PowerShell 7 запустите `./scripts/verify-exam.ps1`. Скрипт создаёт демонстрационный матч и возвращает его ID и ID трассировки. После пересоздания контейнеров запустите его с `-ExistingMatchId <ID>` для проверки сохранения матча.

Pipeline проверяет доступность защищённого REST по HTTP 401 без токена и OAuth2 redirect Gateway. Авторизованные запросы и полный браузерный вход проверяются отдельным сценарием выше.

### Остановка и диагностика

```powershell
# Остановка Jenkins и Git, затем приложения
docker compose -f compose.jenkins.yml stop
docker compose stop
# Для удаления контейнеров и сети с сохранением томов
docker compose -f compose.jenkins.yml down
docker compose down
```

- При конфликте портов измените нужный порт в `.env`. Для OAuth2 используйте имя `localhost` в адресах Gateway и Keycloak. Если меняете порт Gateway после импорта, исправьте redirect URI клиента `footballscore-bff` в существующем realm.
- При ожидании готовности проверьте `docker compose ps` и `docker compose logs --tail 100 keycloak demo-rest audit-service gateway-service`. PostgreSQL и RabbitMQ на старом томе могут ожидать ранее настроенные пароли.
- Если Jenkins не видит ветку, выполните `docker compose -f compose.jenkins.yml exec -T jenkins git ls-remote git://git-source/footballscore.git`. Проверьте каталог `.git` и наличие коммита с `Jenkinsfile` в указанной ветке.
- Если Testcontainers сообщает об ошибке Docker, проверьте `docker compose -f compose.jenkins.yml exec -T jenkins docker version` и `docker compose -f compose.jenkins.yml exec -T jenkins getent hosts host.docker.internal`. Запись `extra_hosts` с `host-gateway` обеспечивает разрешение имени на Linux Engine. Полную совместимость обновлённой конфигурации с Desktop и Engine следует подтвердить интеграционными тестами.
- Если в Grafana пустой график, проверьте Prometheus Targets, создайте новый запрос аудита и выберите последние 15 минут. Для ошибок сбора логов или трассировок откройте логи `alloy`, `otel-collector` и `tempo`.

Описание конфигурации и фактические результаты проверок приведены в [отчёте к зачёту](docs/EXAM_REPORT.md).
