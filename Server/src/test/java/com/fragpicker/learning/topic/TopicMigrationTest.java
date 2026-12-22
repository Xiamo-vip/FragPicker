package com.fragpicker.learning.topic;

import java.sql.*;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="DB_TEST_URL", matches=".+")
class TopicMigrationTest {
    @Test void incrementalV45UpgradePreservesExistingContentAndIsRepeatable() throws Exception {
        String schema="fragpicker_topic_upgrade_"+UUID.randomUUID().toString().replace("-", "");
        String original=System.getenv("DB_TEST_URL"),user=System.getenv("DB_TEST_USERNAME"),password=System.getenv("DB_TEST_PASSWORD");
        int q=original.indexOf('?');String address=q<0?original:original.substring(0,q);
        String url=address.substring(0,address.lastIndexOf('/')+1)+schema+(q<0?"":original.substring(q));
        try(var admin=DriverManager.getConnection(original,user,password);var manage=admin.createStatement()) {
            manage.execute("CREATE DATABASE "+schema+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            try {
                Flyway.configure().dataSource(url,user,password).target("45").load().migrate();
                try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()) {
                    s.execute("INSERT INTO users(id,username,username_normalized,password_hash) VALUES(1,'原有账号','legacy','fixture')");
                    s.execute("INSERT INTO fragments(id,user_id,source_url,source_hash,source_host,business_date,business_zone,status,created_at) VALUES(1,1,'https://b23.tv/legacy',REPEAT('a',64),'b23.tv','2026-01-01','Asia/Shanghai','READY',UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO knowledge_segments(id,user_id,fragment_id,start_ms,end_ms,note,created_at,updated_at) VALUES(1,1,1,1000,3000,'迁移前的中文笔记',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO fragment_knowledge(fragment_id,user_id,duration_ms,summary,keywords,completed_at) VALUES(1,1,5000,'原始视频摘要',JSON_ARRAY('知识'),UTC_TIMESTAMP(3))");
                }
                var flyway=Flyway.configure().dataSource(url,user,password).target("46").load();assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);assertThat(flyway.info().current().getVersion().toString()).isEqualTo("46");assertThat(flyway.migrate().migrationsExecuted).isZero();
                try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()) {
                    try(var rows=s.executeQuery("SELECT u.username,f.source_url,k.summary,s.note,s.revision FROM users u JOIN fragments f ON f.user_id=u.id JOIN fragment_knowledge k ON k.fragment_id=f.id JOIN knowledge_segments s ON s.fragment_id=f.id WHERE u.id=1")) {
                        assertThat(rows.next()).isTrue();assertThat(rows.getString(1)).isEqualTo("原有账号");assertThat(rows.getString(2)).isEqualTo("https://b23.tv/legacy");assertThat(rows.getString(3)).isEqualTo("原始视频摘要");assertThat(rows.getString(4)).isEqualTo("迁移前的中文笔记");assertThat(rows.getLong(5)).isEqualTo(1);assertThat(rows.next()).isFalse();
                    }
                    for(String table:new String[]{"learning_topics","learning_topic_fragments","model_usage","review_events"})
                        try(var rows=s.executeQuery("SELECT COUNT(*) FROM "+table)){assertThat(rows.next()).isTrue();assertThat(rows.getLong(1)).as(table).isZero();}
                    s.execute("INSERT INTO learning_topics(id,user_id,request_key,request_hash,name,description,created_at,updated_at) VALUES(1,1,'00000000-0000-0000-0000-000000000001',REPEAT('b',64),'迁移后专题','',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO learning_topic_fragments(topic_id,user_id,fragment_id,joined_at) VALUES(1,1,1,UTC_TIMESTAMP(3))");
                    assertThatThrownBy(()->s.execute("UPDATE learning_topics SET revision=0 WHERE id=1")).isInstanceOf(SQLException.class);
                    assertThatThrownBy(()->s.execute("UPDATE learning_topics SET name='' WHERE id=1")).isInstanceOf(SQLException.class);
                    assertThatThrownBy(()->s.execute("INSERT INTO learning_topic_fragments(topic_id,user_id,fragment_id,joined_at) VALUES(1,1,1,UTC_TIMESTAMP(3))")).isInstanceOf(SQLException.class);
                    try(var rows=s.executeQuery("SELECT GROUP_CONCAT(column_name ORDER BY ordinal_position) FROM information_schema.key_column_usage WHERE table_schema=DATABASE() AND constraint_name='fk_topic_member_video'")){assertThat(rows.next()).isTrue();assertThat(rows.getString(1)).isEqualTo("fragment_id,user_id");}
                    s.execute("DELETE FROM fragments WHERE id=1");try(var rows=s.executeQuery("SELECT COUNT(*) FROM learning_topic_fragments")){assertThat(rows.next()).isTrue();assertThat(rows.getLong(1)).isZero();}
                }
            } finally { manage.execute("DROP DATABASE IF EXISTS "+schema); }
        }
    }
}
