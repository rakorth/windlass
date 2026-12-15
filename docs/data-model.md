# Notification data model

## Notification

## JSON contract

| Field | JSON type | POST behavior | PUT behavior |
| --- | --- | --- | --- |
| `id` | string (UUID) | Generated; do not send | Immutable; identify target in URL |
| `title` | string | Required, nonblank, max 200 characters | Required, same validation |
| `description` | string | Optional, max 10,000 characters; missing/null becomes `""` | Missing/null becomes `""` |
| `notification_source` | string | Required, nonblank, max 200 characters | Required, same validation |
| `received_on` | ISO 8601 timestamp string | Missing/null uses server's current instant | Missing/null retains stored value |
| `metadata_map` | object | Missing/null becomes `{}` | Missing/null becomes `{}` |
| `external_links` | object with string values | Missing/null becomes `{}` | Missing/null becomes `{}` |
| `unread` | boolean | Server initializes to `true`; do not send | Preserved; do not send |
| `external_id` | string | Optional, nonblank, max 200 characters, trimmed; unique per source; an existing match is returned instead of creating a duplicate | Ignored; stored value is preserved |

Title and source are stripped of leading/trailing whitespace when stored; length
validation applies to submitted strings. Description retains its whitespace.
Use timestamps with an explicit timezone, preferably UTC `Z`; responses use
Java `Instant` serialization. The browser displays them in local time.

`metadata_map` supports nested JSON objects, arrays, strings, numbers, booleans,
and null values. It has no domain-specific schema. Use `external_id`, not
metadata, for deduplication.

`external_id` is omitted from responses when the notification has none.

`external_links` maps nonblank labels to nonblank absolute HTTP/HTTPS URLs. Each
URL must parse with a host. Relative URLs and other schemes are invalid. An
example map is `{"Issue": "https://github.com/example/project/issues/42"}`.

## Example response

```json
{
  "id": "3d174fe4-beb7-4901-a240-bce40261e1e7",
  "title": "Build complete",
  "description": "Release build passed.",
  "notification_source": "CI",
  "received_on": "2026-09-29T12:00:00Z",
  "metadata_map": {"build_id": "build-42", "success": true},
  "external_links": {"Build": "https://ci.example.com/builds/42"},
  "unread": true,
  "external_id": "build-42"
}
```

This is illustrative, not an existing record. Omit `id` and `unread` when using
its content as a create/update request.

## PostgreSQL representation

The `notifications` table stores ID, title, description, source, and timestamp as
TEXT. Both maps are serialized JSON in TEXT columns. `unread` is INTEGER with a
check restricting it to `0` or `1`; its default is `1`. All columns except the
nullable `external_id` are NOT NULL. A partial unique index on
`(notification_source, external_id)` enforces deduplication when `external_id` is
set; inserts use `ON CONFLICT DO NOTHING`, so concurrent duplicates are safe.
The ID is the primary key. Length, URL, and JSON-object validation is enforced by
the application rather than equivalent PostgreSQL constraints.

The service uses `JdbcTemplate`, parameterized SQL, and a connection pool.
Collections are sorted by descending UTC receipt time, with `id` as the tie breaker.

## Startup and migration

Flyway initializes the PostgreSQL notifications table at startup and tracks
applied versions in `flyway_schema_history`. V2 adds the nullable `external_id`
column and its per-source unique index. See [database migrations](migrations.md)
and [deployment and persistence](deployment.md) for configuration and backups.
