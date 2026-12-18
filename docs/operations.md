# Эксплуатация `subscription-billing`

Сводка конфигурации, таблиц реляционного хранилища и событий транзакционного аудита. Описание предметной модели и HTTP API приведено в [`README.md`](../README.md).

## Свойства конфигурации (`application.properties`)

| Свойство | Значение по умолчанию | Назначение |
|---|---|---|
| `spring.application.name` | `subscription-billing` | Имя сервиса в контексте Spring Boot |
| `spring.datasource.url` | `jdbc:h2:mem:billing;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1` | Встроенная БД H2 в режиме совместимости с PostgreSQL |
| `spring.datasource.driver-class-name` | `org.h2.Driver` | JDBC-драйвер хранилища |
| `spring.sql.init.mode` | `never` | Отключение скриптов Spring SQL: схема управляется версионными миграциями Flyway (`classpath:db/migration`) |
| `billing.gateway.base-url` | `http://localhost:8099` | Базовый URL внешнего платёжного шлюза |
| `billing.gateway.connect-timeout` | `PT1S` | Таймаут установления соединения со шлюзом |
| `billing.gateway.read-timeout` | `PT2S` | Таймаут ожидания ответа шлюза |
| `billing.gateway.max-attempts` | `3` | Максимальное число вызовов шлюза на списание или возврат |
| `billing.gateway.initial-backoff` | `PT0.2S` | Начальная пауза перед повтором (удваивается на каждой следующей попытке) |
| `billing.gateway.currency` | `USD` | Валюта списаний в платёжном шлюзе |
| `billing.gateway.webhook-secret` | `${BILLING_GATEWAY_WEBHOOK_SECRET:local-dev-secret}` | Секрет HMAC-SHA256 для проверки вебхуков; в эксплуатации задаётся переменной `BILLING_GATEWAY_WEBHOOK_SECRET` |
| `billing.gateway.signature-tolerance` | `PT5M` | Допустимое расхождение времени подписи `t` и часов сервиса |
| `billing.payments.stuck-after` | `PT15M` | Возраст платежа или возврата `PENDING`, после которого запись берётся в сверку |
| `billing.payments.reconcile-interval` | `PT1M` | Интервал и начальная задержка фоновой сверки зависших операций |
| `billing.outbox.publish-interval` | `PT1S` | Интервал и начальная задержка фоновой публикации событий outbox |

## Реляционная схема (миграции Flyway `src/main/resources/db/migration/`)

Схема создаётся и обновляется миграциями Flyway (`V1__baseline.sql` — базовая схема, `V2__payments.sql` — таблицы платежей, возвратов, outbox и событий вебхуков; история хранится в `flyway_schema_history`).

| Таблица | Ключи и ограничения | Назначение |
|---|---|---|
| `plans` | `PRIMARY KEY (code)` | Каталог тарифных планов (`MONTHLY` / `ANNUAL`, базовая ставка за место, квота за место, ставка перерасхода) |
| `accounts` | `PRIMARY KEY (id)`, `UNIQUE (external_ref)` | Организации-клиенты и их статус (`ACTIVE`, `SUSPENDED`) |
| `subscriptions` | `PRIMARY KEY (id)`, `FOREIGN KEY (account_id, plan_code)`, поле `version` | Подписки, границы текущего периода `[period_start, period_end)` и версия оптимистической блокировки |
| `usage_records` | `PRIMARY KEY (id)`, `UNIQUE (subscription_id, idempotency_key)` | События потребления ресурсов с защитой от дублей |
| `invoices` | `PRIMARY KEY (id)`, `FOREIGN KEY (subscription_id, account_id)` | Выставленные счета (`RECURRING`, `OVERAGE`) и их статус (`OPEN`, `PAID`, `VOID`) |
| `invoice_lines` | `PRIMARY KEY (id)`, `FOREIGN KEY (invoice_id) ON DELETE CASCADE` | Строки счёта в порядке `line_order` |
| `audit_events` | `PRIMARY KEY (id)`, `UNIQUE (seq)` | Журнал доменных событий, записываемый в одной транзакции с изменением состояния |
| `payments` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, `UNIQUE (invoice_id, idempotency_key)`, `FOREIGN KEY (invoice_id, account_id)` | Платежи счетов через шлюз, число попыток, накопленная сумма возвратов и статус (`PENDING`, `SUCCEEDED`, `FAILED`, `PARTIALLY_REFUNDED`, `REFUNDED`) |
| `refunds` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, `UNIQUE (payment_id, idempotency_key)`, `FOREIGN KEY (payment_id)` | Частичные и полные возвраты платежей (`PENDING`, `SUCCEEDED`, `FAILED`) |
| `outbox_events` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, индекс `(published_at, seq)` | Исходящие интеграционные события в JSON с отметкой времени публикации `published_at` |
| `payment_gateway_events` | `PRIMARY KEY (event_id)` | Принятые события вебхуков шлюза для дедупликации повторных доставок |

## События outbox (`outbox_events`)

Публикуются фоновой задачей по `billing.outbox.publish-interval` в порядке `seq` (до 100 записей за запуск); адаптер пишет событие в лог и проставляет `published_at`.

| `event_type` | `aggregate_type` / `aggregate_id` | Поля `payload` (JSON) |
|---|---|---|
| `INVOICE_PAID` | `INVOICE` / `invoiceId` | `invoiceId`, `accountId`, `subscriptionId`, `paymentId`, `amount`, `paidAt` |
| `PAYMENT_FAILED` | `PAYMENT` / `paymentId` | `paymentId`, `invoiceId`, `reason` |
| `PAYMENT_REFUNDED` | `PAYMENT` / `paymentId` | `paymentId`, `refundId`, `amount`, `refundedTotal` |

## События аудита

| `entity_type` | `event_type` | Когда записывается |
|---|---|---|
| `ACCOUNT` | `ACCOUNT_CREATED` | Создание организации |
| `ACCOUNT` | `ACCOUNT_SUSPENDED` | Перевод активной организации в `SUSPENDED` |
| `ACCOUNT` | `ACCOUNT_ACTIVATED` | Возврат приостановленной организации в `ACTIVE` |
| `SUBSCRIPTION` | `SUBSCRIPTION_CREATED` | Оформление новой подписки |
| `SUBSCRIPTION` | `SUBSCRIPTION_PAUSED` | Приостановка активной подписки |
| `SUBSCRIPTION` | `SUBSCRIPTION_RESUMED` | Возобновление приостановленной подписки |
| `SUBSCRIPTION` | `SUBSCRIPTION_CANCELED` | Отмена подписки |
| `SUBSCRIPTION` | `PERIOD_CLOSED` | Закрытие расчётного периода и переход к следующему |
| `INVOICE` | `INVOICE_ISSUED` | Выпуск счёта (`RECURRING` или `OVERAGE`) |
| `INVOICE` | `INVOICE_PAID` | Оплата открытого счёта (ручная отметка или успешный платёж через шлюз) |
| `INVOICE` | `INVOICE_VOIDED` | Аннулирование открытого счёта |
| `PAYMENT` | `PAYMENT_SUCCEEDED` | Успешное завершение платежа через шлюз (`invoiceId=…,amount=…,chargeId=…`) |
| `PAYMENT` | `PAYMENT_REFUNDED` | Успешный возврат по платежу (`refundId=…,amount=…,refundedTotal=…`) |
