-- Persistent logical-database identity for binding disconnected clients to server-local IDs.
-- Backup/restore includes this row; a fresh database receives a different identity.
CREATE TABLE server_instance (
 id TINYINT NOT NULL PRIMARY KEY,
 instance_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 CONSTRAINT ck_server_instance_singleton CHECK (id = 1)
) ENGINE=InnoDB;
INSERT INTO server_instance (id, instance_id) VALUES (1, LOWER(UUID()));
