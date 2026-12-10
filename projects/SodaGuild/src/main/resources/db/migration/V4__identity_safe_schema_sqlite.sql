-- v4 identity-safe SQLite schema. Java SchemaV4 applies this layout programmatically.
CREATE TABLE IF NOT EXISTS guilds (
  guild_id INTEGER PRIMARY KEY AUTOINCREMENT,
  guild_name TEXT NOT NULL,
  guild_name_plain TEXT NOT NULL,
  guild_name_normalized TEXT NOT NULL UNIQUE,
  guild_owner TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  level INTEGER NOT NULL DEFAULT 1,
  experience INTEGER NOT NULL DEFAULT 0,
  daily_experience INTEGER NOT NULL DEFAULT 0,
  tag TEXT NOT NULL DEFAULT '',
  tag_color TEXT NOT NULL DEFAULT '',
  motd TEXT NOT NULL DEFAULT '',
  public_guild INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS guild_members (
  guild_id INTEGER NOT NULL REFERENCES guilds(guild_id) ON DELETE CASCADE,
  player_uuid TEXT NOT NULL UNIQUE,
  role TEXT NOT NULL,
  custom_title TEXT,
  custom_title_format TEXT NOT NULL DEFAULT '',
  nickname TEXT,
  joined_at INTEGER NOT NULL,
  total_contribution INTEGER NOT NULL DEFAULT 0,
  daily_contribution INTEGER NOT NULL DEFAULT 0,
  muted_until INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (guild_id, player_uuid)
);
CREATE TABLE IF NOT EXISTS guild_permissions (guild_id INTEGER NOT NULL REFERENCES guilds(guild_id) ON DELETE CASCADE, permission_key TEXT NOT NULL, minimum_role TEXT NOT NULL, PRIMARY KEY (guild_id, permission_key));
CREATE TABLE IF NOT EXISTS guild_banks (guild_id INTEGER PRIMARY KEY REFERENCES guilds(guild_id) ON DELETE CASCADE, balance INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS guild_bank_ledger (entry_id INTEGER PRIMARY KEY AUTOINCREMENT, guild_id INTEGER NOT NULL REFERENCES guilds(guild_id) ON DELETE CASCADE, actor_uuid TEXT, amount INTEGER NOT NULL, balance_after INTEGER NOT NULL, reason TEXT, created_at INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS player_settings (player_uuid TEXT PRIMARY KEY, guild_invites INTEGER NOT NULL DEFAULT 1, join_notifications INTEGER NOT NULL DEFAULT 1, updated_at INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS guild_schema_history (schema_version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL, details TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS guild_migration_map (legacy_guild_name TEXT PRIMARY KEY, guild_id INTEGER NOT NULL UNIQUE REFERENCES guilds(guild_id) ON DELETE CASCADE);
