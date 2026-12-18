# Эксплуатация `subscription-billing`

Сводка конфигурации, таблиц реляционного хранилища и событий транзакционного аудита. Описание предметной модели и HTTP API приведено в [`README.md`](../README.md).

## Свойства конфигурации (`application.properties`)

| Свойство | Значение по умолчанию | Назначение |
|---|---|---|
| `spring.application.name` | `subscription-billing` | Имя сервиса в контексте Spring Boot |
| `spring.datasource.url` | `jdbc:h2:mem:billing;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1` | Встроенная БД H2 в режиме совместимости с PostgreSQL |
| `spring.datasource.driver-class-name` | `org.h2.Driver` | JDBC-драйвер хранилища |
| `spring.sql.init.mode` | `never` | Отключение инициализации скриптами `schema.sql` (DDL управляется миграциями Flyway) |
| `billing.gateway.base-url` | `http://localhost:8099` | Базовый HTTP-адрес внешнего платёжного шлюза |
| `billing.gateway.connect-timeout` | `PT1S` | Таймаут установления соединения со шлюзом |
| `billing.gateway.read-timeout` | `PT2S` | Таймаут чтения ответа шлюза |
| `billing.gateway.max-attempts` | `3` | Максимальное число вызовов шлюза на операцию списания или возврата |
| `billing.gateway.initial-backoff` | `PT0.2S` | Начальная пауза перед повтором вызова шлюза (удваивается на каждой попытке) |
| `billing.gateway.currency` | `USD` | Валюта списаний, передаваемая в шлюз |
| `billing.gateway.webhook-secret` | `${BILLING_GATEWAY_WEBHOOK_SECRET:local-dev-secret}` | Секрет проверки HMAC-SHA256 вебхуков (задаётся переменной окружения `BILLING_GATEWAY_WEBHOOK_SECRET`) |
| `billing.gateway.signature-tolerance` | `PT5M` | Допустимое расхождение времени подписи `t` и часов сервиса |
| `billing.payments.stuck-after` | `PT15M` | Порог возраста записей `PENDING`, начиная с которого они подлежат сверке |
| `billing.payments.reconcile-interval` | `PT1M` | Период и начальная задержка фоновой сверки зависших платежей и возвратов |
| `billing.outbox.publish-interval` | `PT1S` | Период и начальная задержка фоновой публикации неопубликованных событий outbox |

## Реляционная схема (миграции Flyway `src/main/resources/db/migration/`)

Схема управляется версионными миграциями Flyway (`V1__baseline.sql`, `V2__payments.sql`, история — `flyway_schema_history`).

| Таблица | Ключи и ограничения | Назначение |
|---|---|---|
| `plans` | `PRIMARY KEY (code)` | Каталог тарифных планов (`MONTHLY` / `ANNUAL`, базовая ставка за место, квота за место, ставка перерасхода) |
| `accounts` | `PRIMARY KEY (id)`, `UNIQUE (external_ref)` | Организации-клиенты и их статус (`ACTIVE`, `SUSPENDED`) |
| `subscriptions` | `PRIMARY KEY (id)`, `FOREIGN KEY (account_id, plan_code)`, поле `version` | Подписки, границы текущего периода `[period_start, period_end)` и версия оптимистической блокировки |
| `usage_records` | `PRIMARY KEY (id)`, `UNIQUE (subscription_id, idempotency_key)` | События потребления ресурсов с защитой от дублей |
| `invoices` | `PRIMARY KEY (id)`, `FOREIGN KEY (subscription_id, account_id)` | Выставленные счета (`RECURRING`, `OVERAGE`) и их статус (`OPEN`, `PAID`, `VOID`) |
| `invoice_lines` | `PRIMARY KEY (id)`, `FOREIGN KEY (invoice_id) ON DELETE CASCADE` | Строки счёта в порядке `line_order` |
| `audit_events` | `PRIMARY KEY (id)`, `UNIQUE (seq)` | Журнал доменных событий, записываемый в одной транзакции с изменением состояния |
| `payments` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, `UNIQUE (invoice_id, idempotency_key)`, `FOREIGN KEY (invoice_id, account_id)`, индекс `(status, created_at)` | Платежи по счетам через внешний шлюз и накопленная сумма возвратов |
| `refunds` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, `UNIQUE (payment_id, idempotency_key)`, `FOREIGN KEY (payment_id)`, индекс `(status, created_at)` | Частичные и полные возвраты по платежам |
| `outbox_events` | `PRIMARY KEY (id)`, `UNIQUE (seq)`, индекс `(published_at, seq)` | Транзакционный outbox событий оплаты, отказа и возврата для внешних сервисов |
| `payment_gateway_events` | `PRIMARY KEY (event_id)` | Журнал принятых событий вебхука платёжного шлюза для дедупликации |

## События outbox (`outbox_events`)

| `aggregate_type` | `event_type` | Поля JSON `payload` | Когда записывается |
|---|---|---|---|
| `INVOICE` | `INVOICE_PAID` | `invoiceId`, `accountId`, `subscriptionId`, `paymentId`, `amount`, `paidAt` | Успешное завершение платежа по счёту (ответ шлюза, вебхук или сверка), не более одного раза на счёт |
| `PAYMENT` | `PAYMENT_FAILED` | `paymentId`, `invoiceId`, `reason` | Отказ платежа (`DECLINED:…`, `GATEWAY_REJECTED:…` или `NOT_CHARGED` при сверке) |
| `PAYMENT` | `PAYMENT_REFUNDED` | `paymentId`, `refundId`, `amount`, `refundedTotal` | Успешное завершение частичного или полного возврата (ответ шлюза или сверка) |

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
| `INVOICE` | `INVOICE_PAID` | Оплата открытого счёта (ручная отметка или успешный платёж через шлюз, `total=…`) |
| `INVOICE` | `INVOICE_VOIDED` | Аннулирование открытого счёта |
| `PAYMENT` | `PAYMENT_SUCCEEDED` | Успешное списание по платежу (`invoiceId=…,amount=…,chargeId=…`) |
| `PAYMENT` | `PAYMENT_REFUNDED` | Успешный возврат по платежу (`refundId=…,amount=…,refundedTotal=…`) |
