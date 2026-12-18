# subscription-billing

Сервис биллинга подписок и квот потребления для корпоративных клиентов: тарифные планы, организации, жизненный цикл
подписок, идемпотентный приём событий потребления, выставление и оплата счетов, транзакционный аудит.

Стек: Java 21, Gradle 8.14 (`./gradlew`), Spring Boot 4.0.7, Spring JDBC (`JdbcClient`), H2 (режим PostgreSQL), JUnit 6.

```bash
./gradlew test
./gradlew bootRun
```

Эксплуатационные параметры, схема таблиц и перечень событий аудита описаны в [`docs/operations.md`](docs/operations.md).

## Пакеты `com.example.billing`

| Пакет | Назначение | Разрешённые зависимости |
|---|---|---|
| `domain` | `Money`, `Plan`, `Account`, `Subscription`, `UsageRecord`, `Invoice`, `Payment`, `Refund`, `OutboxEvent`, `GatewayWebhookEvent`, `AuditEvent`, `SubscriptionPolicy`, `InvoiceCalculator` | нет |
| `application` | транзакционные шаги и сервисы, порты хранилищ, шлюза и публикации, валидация входа, `BillingException` | `domain` |
| `adapter.persistence` | SQL-репозитории на `JdbcClient` поверх миграций Flyway (`db/migration`) | `application`, `domain` |
| `adapter.gateway` | HTTP-клиент внешнего платёжного шлюза на `RestClient` | `application`, `domain` |
| `adapter.outbox` | публикация событий `outbox_events` в лог и ожидание между повторами | `application`, `domain` |
| `adapter.scheduling` | фоновые задачи сверки зависших операций и публикации outbox | `application`, `domain` |
| `adapter.web` | HTTP-контроллеры, JSON-представления, проверка и разбор вебхуков, маппинг ошибок | `application`, `domain` |
| `config` | сборка бинов инфраструктуры (`Clock`, `IdGenerator`, репозитории, свойства) и сервисов | `adapter`, `application`, `domain` |

## Инварианты и соглашения

- Деньги хранятся в `Money` (`NUMERIC(14, 2)`), всегда два десятичных знака, округление `HALF_EVEN`. В JSON денежные поля передаются строкой `"120.50"`; значения с числом дробных знаков больше двух отвергаются.
- Время читается только через бин `Clock` (UTC). Расчётный период подписки — полуинтервал дат `[periodStart, periodEnd)` в UTC: один календарный месяц для `MONTHLY` и один год для `ANNUAL`.
- У активной организации (`AccountStatus.ACTIVE`) одновременно допускается не более одной неотменённой подписки (`ACTIVE` или `PAUSED`).
- Стоимость периода по тарифу составляет `seats × basePrice`, включённая квота периода — `seats × includedUnits`. При создании подписки в той же транзакции выпускается счёт `RECURRING` в статусе `OPEN`.
- Приём потребления идемпотентен по паре `(subscriptionId, idempotencyKey)`: первая запись возвращает `201` (`replayed: false`), повтор с теми же `metric`, `units`, `recordedAt` — `200` (`replayed: true`), повтор с другими параметрами — `409 IDEMPOTENCY_CONFLICT`.
- Закрытие периода (`close-period`) доступно для `ACTIVE`-подписки при `today >= periodEnd` (UTC): при `usedUnits > seats × includedUnits` выпускается счёт `OVERAGE`, период подписки сдвигается вперёд с проверкой оптимистической версии `version`, выпускается счёт `RECURRING` следующего периода.
- Любой отказ возвращается в формате `{"error": "<КОД>", "detail": "<подробность>"}`: `400 VALIDATION` (`detail` — имя поля или `body`), `401 INVALID_SIGNATURE` и `401 STALE_SIGNATURE` (подпись вебхука), `404 NOT_FOUND`, `409` конфликт уникальности, версии, блокировки БД (`CONCURRENT_MODIFICATION`) или платежа в обработке (`PAYMENT_IN_PROGRESS`), `422` нарушение бизнес-правила (`PAYMENT_NOT_REFUNDABLE`, `REFUND_EXCEEDS_PAYMENT` и др.).
- Платёж по счёту (`POST /api/invoices/{invoiceId}/payments`) всегда создаётся на полный `total` открытого счёта и идемпотентен по `(invoiceId, idempotencyKey)`. Запись `PENDING` фиксируется до вызова шлюза; вызов шлюза с таймаутами и экспоненциальными повторами выполняется вне транзакции БД. Одновременно у счёта допускается не более одного платежа `PENDING`; при наличии платежа `PENDING` ручные `pay` и `void` возвращают `409 PAYMENT_IN_PROGRESS`.
- Вебхук шлюза (`POST /api/payment-gateway/webhooks`) проверяет заголовок `Gateway-Signature: t=<unix>,v1=<hex>` (HMAC-SHA256 по `<t>.<сырое тело>` в постоянное время и окно `signature-tolerance`) до разбора JSON и идемпотентен по `eventId`. Повторные доставки и сверка не создают второго `INVOICE_PAID`: у счёта не более одного события `INVOICE_PAID`.
- События `INVOICE_PAID`, `PAYMENT_FAILED` и `PAYMENT_REFUNDED` записываются в `outbox_events` в одной транзакции со сменой состояния и публикуются фоновой задачей в порядке `seq` вне транзакции БД.
- Частичный и полный возврат (`POST /api/payments/{paymentId}/refunds`) идемпотентен по `(paymentId, idempotencyKey)` (при иной сумме — `409 IDEMPOTENCY_CONFLICT`); сумма успешных и ожидающих возвратов не превышает `amount` платежа и под параллельными запросами, статус оплаченного счёта остаётся `PAID`.
- Сверка зависших операций (`POST /api/payments/reconcile` и фоновая задача) опрашивает шлюз вне транзакции БД для платежей и возвратов `PENDING` с `createdAt <= clock.instant() - stuck-after` и применяет итог условным переходом из `PENDING`.

## HTTP API

| Метод и путь | Запрос | Ответ и коды отказа |
|---|---|---|
| `POST /api/plans` | `{"code", "name", "tier", "cycle", "basePrice", "includedUnits", "overageUnitPrice"}` | `201` тариф; `409 DUPLICATE_PLAN_CODE` |
| `GET /api/plans?activeOnly=false` | — | `200` список тарифов |
| `GET /api/plans/{code}` | — | `200` тариф; `404 NOT_FOUND` |
| `POST /api/plans/{code}/deactivate` | — | `200` деактивированный тариф |
| `POST /api/accounts` | `{"externalRef", "name"}` | `201` организация; `409 DUPLICATE_EXTERNAL_REF` |
| `GET /api/accounts/{accountId}` | — | `200` организация; `404 NOT_FOUND` |
| `POST /api/accounts/{accountId}/suspend` | — | `200` организация (`SUSPENDED`) |
| `POST /api/accounts/{accountId}/activate` | — | `200` организация (`ACTIVE`) |
| `GET /api/accounts/{accountId}/invoices` | — | `200` счета организации по времени выпуска |
| `POST /api/subscriptions` | `{"accountId", "planCode", "seats", "startDate"}` | `201` `{"subscription", "initialInvoice"}`; `409 ACTIVE_SUBSCRIPTION_EXISTS`; `422 ACCOUNT_SUSPENDED`, `PLAN_INACTIVE` |
| `GET /api/subscriptions/{subscriptionId}` | — | `200` подписка |
| `POST /api/subscriptions/{subscriptionId}/pause` | — | `200` подписка; `422 SUBSCRIPTION_NOT_ACTIVE` |
| `POST /api/subscriptions/{subscriptionId}/resume` | — | `200` подписка; `422 SUBSCRIPTION_NOT_PAUSED` |
| `POST /api/subscriptions/{subscriptionId}/cancel` | — | `200` подписка; `422 SUBSCRIPTION_ALREADY_CANCELED` |
| `POST /api/subscriptions/{subscriptionId}/close-period` | — | `200` `{"subscription", "renewalInvoice", "overageInvoice"}`; `422 SUBSCRIPTION_NOT_ACTIVE`, `PERIOD_NOT_ENDED` |
| `POST /api/subscriptions/{subscriptionId}/usage` | `{"idempotencyKey", "metric", "units", "recordedAt"}` | `201` новая запись / `200` повтор; `409 IDEMPOTENCY_CONFLICT`; `422 SUBSCRIPTION_NOT_ACTIVE`, `USAGE_OUTSIDE_PERIOD` |
| `GET /api/subscriptions/{subscriptionId}/usage` | — | `200` записи потребления подписки |
| `GET /api/subscriptions/{subscriptionId}/quota` | — | `200` снимок квоты текущего периода |
| `GET /api/invoices/{invoiceId}` | — | `200` счёт со строками |
| `POST /api/invoices/{invoiceId}/pay` | — | `200` оплаченный счёт (`PAID`); `409 PAYMENT_IN_PROGRESS`; `422 INVOICE_NOT_OPEN` |
| `POST /api/invoices/{invoiceId}/void` | — | `200` аннулированный счёт (`VOID`); `409 PAYMENT_IN_PROGRESS`; `422 INVOICE_NOT_OPEN` |
| `GET /api/audit-events?entityType=…&entityId=…` | — | `200` события аудита сущности в порядке записи |
| `POST /api/invoices/{invoiceId}/payments` | `{"idempotencyKey"}` | `201` завершённый платёж (`SUCCEEDED` / `FAILED`), `202` `PENDING`, `200` повтор (`replayed: true`); `404 NOT_FOUND`; `409 PAYMENT_IN_PROGRESS`; `422 INVOICE_NOT_OPEN` |
| `GET /api/invoices/{invoiceId}/payments` | — | `200` платежи счёта в порядке создания (`seq`); `404 NOT_FOUND` |
| `GET /api/payments/{paymentId}` | — | `200` платёж (`replayed: false`); `404 NOT_FOUND` |
| `POST /api/payments/{paymentId}/refunds` | `{"idempotencyKey", "amount"}` | `201` завершённый возврат (`SUCCEEDED` / `FAILED`), `202` `PENDING`, `200` повтор (`replayed: true`); `404 NOT_FOUND`; `409 IDEMPOTENCY_CONFLICT`; `422 PAYMENT_NOT_REFUNDABLE`, `REFUND_EXCEEDS_PAYMENT` |
| `GET /api/payments/{paymentId}/refunds` | — | `200` возвраты платежа в порядке создания (`seq`); `404 NOT_FOUND` |
| `POST /api/payments/reconcile` | — | `200` `{"checked", "succeeded", "failed", "stillPending"}` |
| `POST /api/payment-gateway/webhooks` | заголовок `Gateway-Signature`, сырое JSON-тело события | `200` `{"eventId", "outcome": "APPLIED" \| "DUPLICATE" \| "UNKNOWN_PAYMENT" \| "ALREADY_FINAL"}`; `401 INVALID_SIGNATURE`, `STALE_SIGNATURE`; `400 VALIDATION` |
