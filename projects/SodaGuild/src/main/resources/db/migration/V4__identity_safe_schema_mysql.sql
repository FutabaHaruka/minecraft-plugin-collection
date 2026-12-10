-- v4 identity-safe MySQL schema. Java SchemaV4 applies this layout programmatically.
CREATE TABLE IF NOT EXISTS guilds (
  guild_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  guild_name VARCHAR(128) NOT NULL,
  guild_name_plain VARCHAR(128) NOT NULL,
  guild_name_normalized VARCHAR(128) NOT NULL UNIQUE,
  guild_owner VARCHAR(36) NOT NULL,
  created_at BIGINT NOT NULL, updated_at BIGINT NOT NULL,
  level INT NOT NULL DEFAULT 1, experience BIGINT NOT NULL DEFAULT 0, daily_experience BIGINT NOT NULL DEFAULT 0,
  tag VARCHAR(128) NOT NULL, tag_color VARCHAR(64) NOT NULL, motd VARCHAR(1024) NOT NULL, public_guild TINYINT(1) NOT NULL DEFAULT 0
) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS guild_members (guild_id BIGINT NOT NULL, player_uuid VARCHAR(36) NOT NULL UNIQUE, role VARCHAR(16) NOT NULL, custom_title VARCHAR(256), custom_title_format VARCHAR(128) NOT NULL DEFAULT '', nickname VARCHAR(128), joined_at BIGINT NOT NULL, total_contribution BIGINT NOT NULL DEFAULT 0, daily_contribution BIGINT NOT NULL DEFAULT 0, muted_until BIGINT NOT NULL DEFAULT 0, PRIMARY KEY (guild_id, player_uuid), FOREIGN KEY (guild_id) REFERENCES guilds(guild_id) ON DELETE CASCADE) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS guild_permissions (guild_id BIGINT NOT NULL, permission_key VARCHAR(128) NOT NULL, minimum_role VARCHAR(16) NOT NULL, PRIMARY KEY (guild_id, permission_key), FOREIGN KEY (guild_id) REFERENCES guilds(guild_id) ON DELETE CASCADE) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS guild_banks (guild_id BIGINT PRIMARY KEY, balance BIGINT NOT NULL DEFAULT 0, updated_at BIGINT NOT NULL, FOREIGN KEY (guild_id) REFERENCES guilds(guild_id) ON DELETE CASCADE) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS guild_bank_ledger (entry_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, guild_id BIGINT NOT NULL, actor_uuid VARCHAR(36), amount BIGINT NOT NULL, balance_after BIGINT NOT NULL, reason VARCHAR(512), created_at BIGINT NOT NULL, FOREIGN KEY (guild_id) REFERENCES guilds(guild_id) ON DELETE CASCADE) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS player_settings (player_uuid VARCHAR(36) PRIMARY KEY, guild_invites TINYINT(1) NOT NULL DEFAULT 1, join_notifications TINYINT(1) NOT NULL DEFAULT 1, updated_at BIGINT NOT NULL) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS guild_schema_history (schema_version INT PRIMARY KEY, applied_at BIGINT NOT NULL, details VARCHAR(1024) NOT NULL) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS guild_migration_map (legacy_guild_name VARCHAR(128) PRIMARY KEY, guild_id BIGINT NOT NULL UNIQUE, FOREIGN KEY (guild_id) REFERENCES guilds(guild_id) ON DELETE CASCADE) ENGINE=InnoDB;
