-- Optional client-supplied key for idempotent creates, unique per source.
ALTER TABLE notifications ADD COLUMN external_id TEXT;

CREATE UNIQUE INDEX idx_notifications_source_external_id
    ON notifications (notification_source, external_id)
    WHERE external_id IS NOT NULL;
