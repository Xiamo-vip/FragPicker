package com.fragpicker.offline;
import java.sql.*;import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.assertj.core.api.Assertions.*;
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
class OfflineClipMigrationTest {
 @Test void v59ReadyDocumentBytesSurviveV60AndVideoMimeConstraintsRemainStrict()throws Exception{
  String schema="offline_clip_upgrade_"+UUID.randomUUID().toString().replace("-","");String original=System.getenv("DB_TEST_URL"),user=System.getenv("DB_TEST_USERNAME"),password=System.getenv("DB_TEST_PASSWORD");int q=original.indexOf('?');String address=q<0?original:original.substring(0,q),url=address.substring(0,address.lastIndexOf('/')+1)+schema+(q<0?"":original.substring(q));
  try(var admin=DriverManager.getConnection(original,user,password);var manage=admin.createStatement()){
   manage.execute("CREATE DATABASE "+schema+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
   try{
    Flyway.configure().dataSource(url,user,password).target("59").load().migrate();
    try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()){
     s.execute("INSERT INTO users(id,username,username_normalized,password_hash) VALUES(1,'迁移前账号','legacy','fixture')");
     s.execute("INSERT INTO offline_packages(id,user_id,topic_id,request_key,request_hash,selection_json,input_fingerprint,version,state,due_at,manifest,manifest_sha256,manifest_bytes,total_bytes,resource_count,expires_at,created_at,updated_at) VALUES(1,1,7,'00000000-0000-0000-0000-000000000001',REPEAT('a',64),JSON_OBJECT('topicId',7,'includeImages',FALSE),REPEAT('b',64),'OFFLINE_TOPIC_V1','READY',UTC_TIMESTAMP(3),'{}',SHA2('{}',256),2,7,1,DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 1 DAY),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
     s.execute("INSERT INTO offline_package_assets(package_id,user_id,sha256,kind,content_type,size_bytes,body) VALUES(1,1,SHA2('legacy7',256),'DOCUMENT','application/json',7,'legacy7')");
    }
    var f=Flyway.configure().dataSource(url,user,password).target("60").load();assertThat(f.migrate().migrationsExecuted).isOne();assertThat(f.migrate().migrationsExecuted).isZero();
    try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()){
     try(var rows=s.executeQuery("SELECT p.version,p.state,a.body,a.sha256,p.manifest FROM offline_packages p JOIN offline_package_assets a ON a.package_id=p.id WHERE p.id=1")){assertThat(rows.next()).isTrue();assertThat(rows.getString(1)).isEqualTo("OFFLINE_TOPIC_V1");assertThat(rows.getString(2)).isEqualTo("READY");assertThat(rows.getString(3)).isEqualTo("legacy7");assertThat(rows.getString(4)).isEqualTo(com.fragpicker.export.ExportContent.digest("legacy7".getBytes(java.nio.charset.StandardCharsets.UTF_8)));assertThat(rows.getString(5)).isEqualTo("{}");}
     s.execute("INSERT INTO offline_package_assets(package_id,user_id,sha256,kind,content_type,size_bytes,body) VALUES(1,1,REPEAT('c',64),'VIDEO_CLIP','video/mp4',32,REPEAT('x',32))");
     assertThatThrownBy(()->s.execute("UPDATE offline_package_assets SET content_type='image/jpeg' WHERE kind='VIDEO_CLIP'")).isInstanceOf(SQLException.class);
     assertThatThrownBy(()->s.execute("UPDATE offline_package_assets SET body='x',size_bytes=1 WHERE kind='VIDEO_CLIP'")).isInstanceOf(SQLException.class);
     assertThatThrownBy(()->s.execute("UPDATE offline_package_assets SET size_bytes=33 WHERE kind='VIDEO_CLIP'")).isInstanceOf(SQLException.class);
    }
   }finally{manage.execute("DROP DATABASE IF EXISTS "+schema);}
  }
 }
}
