package com.fragpicker.export;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ExportJobMapper {
 record Row(long id,long userId,String requestKey,String requestHash,String selectionJson,String inputFingerprint,String format,String version,String state,long revision,int attempts,LocalDateTime dueAt,String leaseToken,LocalDateTime leaseExpiresAt,Long sizeBytes,String sha256,LocalDateTime expiresAt,String errorCode,LocalDateTime createdAt,LocalDateTime updatedAt,byte[] artifact){@Override public String toString(){return "ExportJob[id="+id+"]";}}
 record Ref(long id,long userId){}
 String C="id,user_id,request_key,request_hash,CAST(selection_json AS CHAR) selection_json,input_fingerprint,format,version,state,revision,attempts,due_at,lease_token,lease_expires_at,size_bytes,sha256,expires_at,error_code,created_at,updated_at";
 @Select("SELECT "+C+",NULL artifact FROM export_jobs WHERE user_id=#{owner} AND id=#{id}") Row get(@Param("owner")long owner,@Param("id")long id);
 @Select("SELECT "+C+",NULL artifact FROM export_jobs WHERE user_id=#{owner} AND id=#{id} FOR UPDATE") Row lock(@Param("owner")long owner,@Param("id")long id);
 @Select("SELECT "+C+",artifact FROM export_jobs WHERE user_id=#{owner} AND id=#{id}") Row file(@Param("owner")long owner,@Param("id")long id);
 @Select("SELECT "+C+",NULL artifact FROM export_jobs WHERE user_id=#{owner} AND request_key=#{key}") Row receipt(@Param("owner")long owner,@Param("key")String key);
 @Select("<script>SELECT "+C+",NULL artifact FROM export_jobs WHERE user_id=#{owner}<if test=\"before != null\"> AND id &lt; #{before}</if> ORDER BY id DESC LIMIT #{limit}</script>") List<Row> page(@Param("owner")long owner,@Param("before")Long before,@Param("limit")int limit);
 @Select("SELECT COUNT(*) FROM export_jobs WHERE user_id=#{owner} AND state IN ('PENDING','RUNNING','SUCCEEDED')") long retained(@Param("owner")long owner);
 @Insert("INSERT INTO export_jobs(user_id,request_key,request_hash,selection_json,input_fingerprint,format,version,due_at,created_at,updated_at) VALUES(#{owner},#{key},#{hash},#{selection},#{input},#{format},'PORTABLE_KNOWLEDGE_V1',#{now},#{now},#{now})") void insert(@Param("owner")long owner,@Param("key")String key,@Param("hash")String hash,@Param("selection")String selection,@Param("input")String input,@Param("format")String format,@Param("now")LocalDateTime now);
 @Select("SELECT e.id,e.user_id FROM export_jobs e JOIN users u ON u.id=e.user_id AND u.enabled=TRUE WHERE (e.state='PENDING' AND e.due_at<=#{now}) OR (e.state='RUNNING' AND e.lease_expires_at<=#{now}) ORDER BY e.due_at,e.id LIMIT 1") Ref next(@Param("now")LocalDateTime now);
 @Update("UPDATE export_jobs SET state='RUNNING',revision=revision+1,attempts=attempts+1,lease_token=#{token},lease_expires_at=#{expires},error_code=NULL,updated_at=#{now} WHERE user_id=#{owner} AND id=#{id}") void claim(@Param("owner")long owner,@Param("id")long id,@Param("token")String token,@Param("expires")LocalDateTime expires,@Param("now")LocalDateTime now);
 @Update("UPDATE export_jobs SET lease_expires_at=#{expires},updated_at=#{now} WHERE user_id=#{owner} AND id=#{id} AND state='RUNNING' AND lease_token=#{token} AND revision=#{revision} AND lease_expires_at>#{now}") int renew(@Param("owner")long owner,@Param("id")long id,@Param("token")String token,@Param("revision")long revision,@Param("expires")LocalDateTime expires,@Param("now")LocalDateTime now);
 @Update("UPDATE export_jobs SET state=#{state},revision=revision+1,artifact=NULL,size_bytes=NULL,sha256=NULL,expires_at=NULL,lease_token=NULL,lease_expires_at=NULL,error_code=#{error},updated_at=#{now} WHERE user_id=#{owner} AND id=#{id}") void stop(@Param("owner")long owner,@Param("id")long id,@Param("state")String state,@Param("error")String error,@Param("now")LocalDateTime now);
 @Update("UPDATE export_jobs SET state='SUCCEEDED',revision=revision+1,artifact=#{bytes},size_bytes=#{size},sha256=#{sha},expires_at=#{expires},lease_token=NULL,lease_expires_at=NULL,updated_at=#{now} WHERE user_id=#{owner} AND id=#{id} AND state='RUNNING' AND revision=#{revision} AND lease_token=#{token} AND lease_expires_at>#{now}") int complete(@Param("owner")long owner,@Param("id")long id,@Param("revision")long revision,@Param("token")String token,@Param("bytes")byte[] bytes,@Param("size")long size,@Param("sha")String sha,@Param("expires")LocalDateTime expires,@Param("now")LocalDateTime now);
 @Update("UPDATE export_jobs SET state='EXPIRED',revision=revision+1,artifact=NULL,size_bytes=NULL,sha256=NULL,expires_at=NULL,error_code='EXPORT_EXPIRED',updated_at=#{now} WHERE state='SUCCEEDED' AND expires_at<=#{now} LIMIT 20") int expire(@Param("now")LocalDateTime now);
}
