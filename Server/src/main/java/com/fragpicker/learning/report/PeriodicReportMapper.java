package com.fragpicker.learning.report;

import java.time.*;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface PeriodicReportMapper {
    record Row(long id,long userId,String periodKind,LocalDate startDate,LocalDate endDate,String creationOrigin,String formatVersion,
        String state,long revision,int attempts,LocalDateTime dueAt,String leaseToken,LocalDateTime leaseExpiresAt,
        String fingerprint,Long snapshotRevision,LocalDateTime observedAt,LocalDateTime builtAt,LocalDateTime nextCheckAt,
        String errorCode,LocalDateTime createdAt,LocalDateTime updatedAt,String snapshotJson){@Override public String toString(){return "PeriodicReportRow[id="+id+"]";}}
    record Ref(long id,long userId){}
    record Receipt(String commandKind,String requestHash,long reportId,long resultRevision){}
    String BASE="id,user_id,period_kind,start_date,end_date,creation_origin,format_version,state,revision,attempts,due_at,lease_token,lease_expires_at,fingerprint,snapshot_revision,observed_at,built_at,next_check_at,error_code,created_at,updated_at";
    @Select("SELECT "+BASE+",CAST(snapshot_json AS CHAR) snapshot_json FROM periodic_reports WHERE user_id=#{owner} AND id=#{id}")
    Row get(@Param("owner")long owner,@Param("id")long id);
    @Select("SELECT "+BASE+",CAST(snapshot_json AS CHAR) snapshot_json FROM periodic_reports WHERE user_id=#{owner} AND id=#{id} FOR UPDATE")
    Row lock(@Param("owner")long owner,@Param("id")long id);
    @Select("SELECT "+BASE+",CAST(snapshot_json AS CHAR) snapshot_json FROM periodic_reports WHERE user_id=#{owner} AND period_kind=#{kind} AND start_date=#{start}")
    Row window(@Param("owner")long owner,@Param("kind")String kind,@Param("start")LocalDate start);
    @Select("<script>SELECT "+BASE+",NULL snapshot_json FROM periodic_reports WHERE user_id=#{owner}<if test=\"kind != null\"> AND period_kind=#{kind}</if><if test=\"before != null\"> AND id &lt; #{before}</if> ORDER BY id DESC LIMIT #{limit}</script>")
    List<Row> page(@Param("owner")long owner,@Param("kind")String kind,@Param("before")Long before,@Param("limit")int limit);
    @Insert("INSERT INTO periodic_reports(user_id,period_kind,start_date,end_date,creation_origin,format_version,due_at,next_check_at,created_at,updated_at) VALUES(#{owner},#{p.kind},#{p.startDate},#{p.endExclusive},#{origin},'PERIODIC_REPORT_FACTS_V1',#{now},#{now},#{now},#{now})")
    void insert(@Param("owner")long owner,@Param("p")ReportPeriod period,@Param("origin")String origin,@Param("now")LocalDateTime now);
    @Select("SELECT command_kind,request_hash,report_id,result_revision FROM periodic_report_requests WHERE user_id=#{owner} AND request_key=#{key}")
    Receipt receipt(@Param("owner")long owner,@Param("key")String key);
    @Insert("INSERT INTO periodic_report_requests(user_id,request_key,command_kind,request_hash,report_id,result_revision,created_at) VALUES(#{owner},#{key},#{kind},#{hash},#{id},#{revision},#{now})")
    void insertReceipt(@Param("owner")long owner,@Param("key")String key,@Param("kind")String kind,@Param("hash")String hash,@Param("id")long id,@Param("revision")long revision,@Param("now")LocalDateTime now);
    String CLEAR="snapshot_json=NULL,fingerprint=NULL,snapshot_revision=NULL,observed_at=NULL,built_at=NULL,lease_token=NULL,lease_expires_at=NULL";
    @Update("UPDATE periodic_reports SET "+CLEAR+",format_version='PERIODIC_REPORT_FACTS_V1',state='PENDING',revision=revision+1,attempts=0,due_at=#{now},next_check_at=#{now},error_code=NULL,updated_at=#{now} WHERE user_id=#{owner} AND id=#{id}")
    void enqueue(@Param("owner")long owner,@Param("id")long id,@Param("now")LocalDateTime now);
    @Update("UPDATE periodic_reports SET "+CLEAR+",state=#{state},revision=revision+1,error_code=#{error},updated_at=#{now} WHERE user_id=#{owner} AND id=#{id}")
    void stop(@Param("owner")long owner,@Param("id")long id,@Param("state")String state,@Param("error")String error,@Param("now")LocalDateTime now);
    @Select("SELECT COUNT(*) FROM periodic_reports WHERE user_id=#{owner} AND state IN ('PENDING','RUNNING')")
    long active(@Param("owner")long owner);
    @Update("UPDATE periodic_reports SET end_date=#{end} WHERE user_id=#{owner} AND id=#{id}")
    void repairWindow(@Param("owner")long owner,@Param("id")long id,@Param("end")LocalDate end);
    @Select("SELECT r.id,r.user_id FROM periodic_reports r JOIN users u ON u.id=r.user_id AND u.enabled=TRUE WHERE (r.state='PENDING' AND r.due_at<=#{now}) OR (r.state='RUNNING' AND r.lease_expires_at<=#{now}) ORDER BY r.due_at,r.id LIMIT 1")
    Ref nextDue(@Param("now")LocalDateTime now);
    @Update("UPDATE periodic_reports SET state='RUNNING',revision=revision+1,attempts=attempts+1,lease_token=#{token},lease_expires_at=#{expires},error_code=NULL,updated_at=#{now} WHERE user_id=#{owner} AND id=#{id}")
    void claim(@Param("owner")long owner,@Param("id")long id,@Param("token")String token,@Param("expires")LocalDateTime expires,@Param("now")LocalDateTime now);
    @Update("UPDATE periodic_reports SET state='SUCCEEDED',snapshot_json=#{text},fingerprint=#{fingerprint},snapshot_revision=#{revision}+1,revision=#{revision}+1,observed_at=#{observed},built_at=#{now},next_check_at=#{check},lease_token=NULL,lease_expires_at=NULL,error_code=NULL,updated_at=#{now} WHERE user_id=#{owner} AND id=#{id} AND state='RUNNING' AND revision=#{revision} AND lease_token=#{token} AND lease_expires_at>#{now}")
    int complete(@Param("owner")long owner,@Param("id")long id,@Param("revision")long revision,@Param("token")String token,@Param("text")String text,@Param("fingerprint")String fingerprint,@Param("observed")LocalDateTime observed,@Param("check")LocalDateTime check,@Param("now")LocalDateTime now);
    @Select("SELECT r.id,r.user_id FROM periodic_reports r JOIN users u ON u.id=r.user_id AND u.enabled=TRUE WHERE r.state='SUCCEEDED' AND r.next_check_at<=#{now} ORDER BY r.next_check_at,r.id LIMIT 1")
    Ref nextCheck(@Param("now")LocalDateTime now);
    @Update("UPDATE periodic_reports SET next_check_at=#{next} WHERE user_id=#{owner} AND id=#{id}")
    void checked(@Param("owner")long owner,@Param("id")long id,@Param("next")LocalDateTime next);
    @Select("SELECT u.id FROM users u LEFT JOIN periodic_report_accounts a ON a.user_id=u.id WHERE u.enabled=TRUE AND (a.user_id IS NULL OR a.next_scan_at<=#{now}) ORDER BY COALESCE(a.next_scan_at,'1000-01-01'),u.id LIMIT 1")
    Long nextAccount(@Param("now")LocalDateTime now);
    @Select("SELECT next_scan_at FROM periodic_report_accounts WHERE user_id=#{owner}")
    LocalDateTime accountScan(@Param("owner")long owner);
    @Insert("INSERT INTO periodic_report_accounts(user_id,next_scan_at) VALUES(#{owner},#{next}) ON DUPLICATE KEY UPDATE next_scan_at=#{next}")
    void scanned(@Param("owner")long owner,@Param("next")LocalDateTime next);
    @Select("SELECT MIN(created_at) FROM fragments WHERE user_id=#{owner} AND created_at<=#{now}")
    LocalDateTime firstCollection(@Param("owner")long owner,@Param("now")LocalDateTime now);
    @Select("SELECT next_start_date FROM periodic_report_schedule WHERE user_id=#{owner} AND period_kind=#{kind}")
    LocalDate nextStart(@Param("owner")long owner,@Param("kind")String kind);
    @Insert("INSERT INTO periodic_report_schedule(user_id,period_kind,next_start_date,updated_at) VALUES(#{owner},#{kind},#{next},#{now}) ON DUPLICATE KEY UPDATE next_start_date=#{next},updated_at=#{now}")
    void scheduled(@Param("owner")long owner,@Param("kind")String kind,@Param("next")LocalDate next,@Param("now")LocalDateTime now);
}
