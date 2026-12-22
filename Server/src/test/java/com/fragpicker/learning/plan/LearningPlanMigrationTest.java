package com.fragpicker.learning.plan;

import java.sql.*;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
class LearningPlanMigrationTest {
    @Test void v46UpgradePreservesTopicsSourcesAndNotesWithoutInventingLearning()throws Exception {
        String schema="fragpicker_plan_upgrade_"+UUID.randomUUID().toString().replace("-","");
        String original=System.getenv("DB_TEST_URL"),user=System.getenv("DB_TEST_USERNAME"),password=System.getenv("DB_TEST_PASSWORD");
        int q=original.indexOf('?');String address=q<0?original:original.substring(0,q);
        String url=address.substring(0,address.lastIndexOf('/')+1)+schema+(q<0?"":original.substring(q));
        try(var admin=DriverManager.getConnection(original,user,password);var manage=admin.createStatement()) {
            manage.execute("CREATE DATABASE "+schema+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            try {
                Flyway.configure().dataSource(url,user,password).target("46").load().migrate();
                try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()) {
                    s.execute("INSERT INTO users(id,username,username_normalized,password_hash) VALUES(1,'原有账号','legacy','fixture'),(2,'另一个账号','other','fixture')");
                    s.execute("INSERT INTO fragments(id,user_id,source_url,source_hash,source_host,business_date,business_zone,status,created_at) VALUES(1,1,'https://b23.tv/legacy',REPEAT('a',64),'b23.tv','2026-01-01','Asia/Shanghai','READY',UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO knowledge_segments(id,user_id,fragment_id,start_ms,end_ms,note,created_at,updated_at) VALUES(1,1,1,1000,3000,'原有中文时间笔记',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO learning_topics(id,user_id,request_key,request_hash,name,description,created_at,updated_at) VALUES(1,1,'00000000-0000-0000-0000-000000000001',REPEAT('b',64),'已有专题','已有介绍',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO learning_topic_fragments(topic_id,user_id,fragment_id,joined_at) VALUES(1,1,1,UTC_TIMESTAMP(3))");
                }
                var flyway=Flyway.configure().dataSource(url,user,password).target("47").load();assertThat(flyway.migrate().migrationsExecuted).isOne();assertThat(flyway.info().current().getVersion().toString()).isEqualTo("47");assertThat(flyway.migrate().migrationsExecuted).isZero();
                try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()) {
                    try(var r=s.executeQuery("SELECT t.name,t.description,s.note,s.revision FROM learning_topics t JOIN learning_topic_fragments x ON x.topic_id=t.id JOIN knowledge_segments s ON s.fragment_id=x.fragment_id AND s.user_id=x.user_id")){assertThat(r.next()).isTrue();assertThat(r.getString(1)).isEqualTo("已有专题");assertThat(r.getString(2)).isEqualTo("已有介绍");assertThat(r.getString(3)).isEqualTo("原有中文时间笔记");assertThat(r.getLong(4)).isOne();assertThat(r.next()).isFalse();}
                    for(String table:new String[]{"learning_plans","learning_steps","learning_step_events","model_usage","review_events"})try(var r=s.executeQuery("SELECT COUNT(*) FROM "+table)){assertThat(r.next()).isTrue();assertThat(r.getLong(1)).as(table).isZero();}
                    s.execute("INSERT INTO learning_plans(id,user_id,topic_id,request_key,request_hash,input_hash,request_json,algorithm_version,start_date,days,daily_seconds,original_step_count,created_at,updated_at) VALUES(1,1,1,'00000000-0000-0000-0000-000000000002',REPEAT('c',64),REPEAT('d',64),JSON_OBJECT(),'fixture','2026-12-25',7,1200,1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                    assertThatThrownBy(()->s.execute("UPDATE learning_plans SET days=29 WHERE id=1")).isInstanceOf(SQLException.class);
                    assertThatThrownBy(()->s.execute("UPDATE learning_plans SET user_id=2 WHERE id=1")).isInstanceOf(SQLException.class);
                    assertThatThrownBy(()->s.execute("UPDATE learning_plans SET deleted=TRUE WHERE id=1")).isInstanceOf(SQLException.class);
                    s.execute("INSERT INTO learning_steps(id,user_id,plan_id,ordinal,day_no,step_kind,material_key,fragment_id,segment_id,estimated_seconds) VALUES(1,1,1,0,1,'LEARN','S:1',1,1,30)");
                    assertThatThrownBy(()->s.execute("UPDATE learning_steps SET completed=TRUE WHERE id=1")).isInstanceOf(SQLException.class);
                    s.execute("INSERT INTO learning_step_events(user_id,event_key,step_id,expected_revision,completed,applied,received_at) VALUES(1,'00000000-0000-0000-0000-000000000003',1,1,FALSE,FALSE,UTC_TIMESTAMP(3))");
                    s.execute("DELETE FROM knowledge_segments WHERE id=1");
                    for(String table:new String[]{"learning_steps","learning_step_events"})try(var r=s.executeQuery("SELECT COUNT(*) FROM "+table)){assertThat(r.next()).isTrue();assertThat(r.getLong(1)).isZero();}
                    s.execute("DELETE FROM learning_topics WHERE id=1");try(var r=s.executeQuery("SELECT COUNT(*) FROM learning_plans")){assertThat(r.next()).isTrue();assertThat(r.getLong(1)).isZero();}
                    try(var r=s.executeQuery("SELECT COUNT(*) FROM fragments")){assertThat(r.next()).isTrue();assertThat(r.getLong(1)).isOne();}
                }
            }finally{manage.execute("DROP DATABASE IF EXISTS "+schema);}
        }
    }
}
