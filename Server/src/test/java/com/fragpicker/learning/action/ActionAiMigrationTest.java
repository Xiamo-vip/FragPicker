package com.fragpicker.learning.action;

import java.sql.*;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
class ActionAiMigrationTest {
    @Test void v49UpgradePreservesActionsAndEventsAndScopesModelOrigins()throws Exception{
        String schema="fragpicker_action_ai_upgrade_"+UUID.randomUUID().toString().replace("-","");
        String original=System.getenv("DB_TEST_URL"),user=System.getenv("DB_TEST_USERNAME"),password=System.getenv("DB_TEST_PASSWORD");
        int q=original.indexOf('?');String address=q<0?original:original.substring(0,q);String url=address.substring(0,address.lastIndexOf('/')+1)+schema+(q<0?"":original.substring(q));
        try(var admin=DriverManager.getConnection(original,user,password);var manage=admin.createStatement()){
            manage.execute("CREATE DATABASE "+schema+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            try{
                Flyway.configure().dataSource(url,user,password).target("49").load().migrate();
                try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()){
                    s.execute("INSERT INTO users(id,username,username_normalized,password_hash) VALUES(1,'原有账号','legacy','fixture'),(2,'第二账号','other','fixture')");
                    s.execute("INSERT INTO fragments(id,user_id,source_url,source_hash,source_host,business_date,business_zone,status,created_at) VALUES(1,1,'https://b23.tv/legacy',REPEAT('a',64),'b23.tv','2026-01-01','Asia/Shanghai','READY',UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO knowledge_segments(id,user_id,fragment_id,start_ms,end_ms,note,created_at,updated_at) VALUES(1,1,1,1000,3000,'原有片段中文笔记',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO learning_topics(id,user_id,request_key,request_hash,name,description,created_at,updated_at) VALUES(1,1,'00000000-0000-0000-0000-000000000001',REPEAT('b',64),'保留专题','',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO learning_topic_fragments(topic_id,user_id,fragment_id,joined_at) VALUES(1,1,1,UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO learning_plans(id,user_id,topic_id,request_key,request_hash,input_hash,request_json,algorithm_version,start_date,days,daily_seconds,original_step_count,created_at,updated_at) VALUES(1,1,1,'00000000-0000-0000-0000-000000000002',REPEAT('c',64),REPEAT('d',64),JSON_OBJECT('goal','原有计划'),'EVIDENCE_TIMEBOX_V1','2026-12-25',7,1200,1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO learning_steps(id,user_id,plan_id,ordinal,day_no,step_kind,material_key,fragment_id,segment_id,estimated_seconds) VALUES(1,1,1,0,1,'LEARN','S:1',1,1,30)");
                }
                try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()){
                    s.execute("INSERT INTO action_items(id,user_id,fragment_id,segment_id,request_key,request_hash,source_fingerprint,source_revision,title,description,result_note,status,completed_at,created_at,updated_at) VALUES(1,1,1,1,'00000000-0000-0000-0000-000000000003',REPEAT('e',64),REPEAT('f',64),1,'历史已完成任务','历史说明','历史结果','COMPLETED',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO action_event_receipts(user_id,event_key,action_id,command_kind,request_hash,expected_revision,result_revision,applied,received_at) VALUES(1,'00000000-0000-0000-0000-000000000005',1,'STATUS',REPEAT('a',64),1,2,TRUE,UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO learning_events(user_id,action_id,event_key,event_kind,provenance,action_revision,source_revision,source_fingerprint,occurred_at,received_at,business_date,business_zone) VALUES(1,1,'00000000-0000-0000-0000-000000000005','PRACTICE_COMPLETED','USER_REPORTED',2,1,REPEAT('f',64),'2026-12-25 16:00:00','2026-12-25 16:00:00','2026-12-26','Asia/Shanghai')");
                }
                try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()){
                    s.execute("INSERT INTO action_items(id,user_id,fragment_id,segment_id,request_key,request_hash,source_fingerprint,source_revision,title,description,result_note,origin,suggestion_version,suggestion_index,suggestion_fingerprint,created_at,updated_at) VALUES(2,1,1,1,'00000000-0000-0000-0000-000000000006',REPEAT('a',64),REPEAT('b',64),1,'原有本地任务','','','USER_REVIEWED_LOCAL','ACTION_LOCAL_RULES_V1',0,REPEAT('c',64),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                }
                var flyway=Flyway.configure().dataSource(url,user,password).target("50").load();assertThat(flyway.migrate().migrationsExecuted).isOne();assertThat(flyway.info().current().getVersion().toString()).isEqualTo("50");assertThat(flyway.migrate().migrationsExecuted).isZero();
                try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()){
                    try(var r=s.executeQuery("SELECT title,result_note,status,origin FROM action_items WHERE id=1")){assertThat(r.next()).isTrue();assertThat(r.getString(1)).isEqualTo("历史已完成任务");assertThat(r.getString(2)).isEqualTo("历史结果");assertThat(r.getString(3)).isEqualTo("COMPLETED");assertThat(r.getString(4)).isEqualTo("USER_CREATED");}
                    try(var r=s.executeQuery("SELECT title,suggestion_version,suggestion_fingerprint FROM action_items WHERE id=2")){assertThat(r.next()).isTrue();assertThat(r.getString(1)).isEqualTo("原有本地任务");assertThat(r.getString(2)).isEqualTo("ACTION_LOCAL_RULES_V1");assertThat(r.getString(3)).isEqualTo("c".repeat(64));}
                    for(String table:new String[]{"action_event_receipts","learning_events","knowledge_segments","learning_plans"})try(var r=s.executeQuery("SELECT COUNT(*) FROM "+table)){assertThat(r.next()).isTrue();assertThat(r.getLong(1)).as(table).isOne();}
                    for(String table:new String[]{"action_ai_jobs","action_model_origins","model_usage"})try(var r=s.executeQuery("SELECT COUNT(*) FROM "+table)){assertThat(r.next()).isTrue();assertThat(r.getLong(1)).as(table).isZero();}
                    assertThatThrownBy(()->s.execute("UPDATE action_items SET origin='USER_REVIEWED_MODEL' WHERE id=1")).isInstanceOf(SQLException.class);
                    s.execute("INSERT INTO fragments(id,user_id,source_url,source_hash,source_host,business_date,business_zone,status,created_at) VALUES(2,2,'https://b23.tv/other',REPEAT('d',64),'b23.tv','2026-01-01','Asia/Shanghai','READY',UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO knowledge_segments(id,user_id,fragment_id,start_ms,end_ms,note,created_at,updated_at) VALUES(2,2,2,1000,3000,'其他资料',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO action_ai_jobs(id,user_id,segment_id,fragment_id,request_key,input_hash,pricing_hash,input_json,algorithm_version,due_at,created_at,updated_at) VALUES(1,1,1,1,'00000000-0000-0000-0000-000000000007',REPEAT('a',64),REPEAT('b',64),JSON_OBJECT(),'ACTION_MODEL_DRAFTS_V1',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)),(2,2,2,2,'00000000-0000-0000-0000-000000000008',REPEAT('a',64),REPEAT('b',64),JSON_OBJECT(),'ACTION_MODEL_DRAFTS_V1',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                    s.execute("INSERT INTO action_items(id,user_id,fragment_id,segment_id,request_key,request_hash,source_fingerprint,source_revision,title,description,result_note,origin,suggestion_version,suggestion_index,suggestion_fingerprint,created_at,updated_at) VALUES(3,1,1,1,'00000000-0000-0000-0000-000000000009',REPEAT('a',64),REPEAT('b',64),1,'人工采纳的模型任务','','','USER_REVIEWED_MODEL','ACTION_MODEL_DRAFTS_V1',0,REPEAT('c',64),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                    String origin="INSERT INTO action_model_origins(action_id,user_id,segment_id,fragment_id,job_id,job_revision,candidate_index,candidate_fingerprint,created_at) VALUES(3,1,1,1,%d,1,0,REPEAT('a',64),UTC_TIMESTAMP(3))";
                    assertThatThrownBy(()->s.execute(origin.formatted(2))).isInstanceOf(SQLException.class);s.execute(origin.formatted(1));assertThatThrownBy(()->s.execute("UPDATE action_model_origins SET candidate_index=5 WHERE action_id=3")).isInstanceOf(SQLException.class);
                    s.execute("DELETE FROM knowledge_segments WHERE id=1");for(String table:new String[]{"action_items","action_event_receipts","learning_events","action_ai_jobs","action_model_origins"})try(var r=s.executeQuery("SELECT COUNT(*) FROM "+table+" WHERE user_id=1")){assertThat(r.next()).isTrue();assertThat(r.getLong(1)).isZero();}
                    try(var r=s.executeQuery("SELECT COUNT(*) FROM action_ai_jobs WHERE user_id=2")){assertThat(r.next()).isTrue();assertThat(r.getLong(1)).isOne();}
                }
            }finally{manage.execute("DROP DATABASE IF EXISTS "+schema);}
        }
    }
}
