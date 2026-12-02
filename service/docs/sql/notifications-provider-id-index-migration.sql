-- Webhook events look notifications up by provider_id; without an index every event scans the table.
ALTER TABLE `notifications` ADD INDEX `notifications_provider_id_IDX` (`provider_id`);
