-- Per-client request limit of the integration API (design doc 8.23); null = setting integration.rateLimitPerMinute
alter table api_clients add column rate_limit_per_minute integer check (rate_limit_per_minute > 0);
