package com.fragpicker.knowledge.claim.compare;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ComparisonJobMapper {
    record Ref(long id,long userId) {}
    record Row(long id,long userId,long videoA,long videoB,Long videoC,Long videoD,String requestKey,String requestFingerprint,String inputHash,String pricingHash,String inputJson,
        String state,String callState,LocalDateTime dueAt,String leaseToken,LocalDateTime leaseExpiresAt,Long usageId,String model,String algorithmVersion,String responseText,String reportJson,int localAttempts,String errorCode,long revision,LocalDateTime createdAt,LocalDateTime updatedAt){
        @Override public String toString(){return "ComparisonJob[id="+id+", state="+state+"]";}
    }
    record NewJob(long owner,long a,long b,Long c,Long d,String key,String requestHash,String inputHash,String pricingHash,String input,String version){}
    String FIELDS="id,user_id,video_a,video_b,video_c,video_d,request_key,request_fingerprint,input_hash,pricing_hash,CAST(input_json AS CHAR) AS input_json,state,call_state,due_at,lease_token,lease_expires_at,usage_id,model,algorithm_version,response_text,CAST(report_json AS CHAR) AS report_json,local_attempts,error_code,revision,created_at,updated_at";
    @Select("SELECT "+FIELDS+" FROM claim_comparison_jobs WHERE user_id=#{owner} AND id=#{id}")Row get(@Param("owner")long owner,@Param("id")long id);
    @Select("SELECT "+FIELDS+" FROM claim_comparison_jobs WHERE user_id=#{owner} AND id=#{id} FOR UPDATE")Row lock(@Param("owner")long owner,@Param("id")long id);
    @Select("SELECT "+FIELDS+" FROM claim_comparison_jobs WHERE user_id=#{owner} AND request_key=#{key}")Row prior(@Param("owner")long owner,@Param("key")String key);
    @Select("SELECT "+FIELDS+" FROM claim_comparison_jobs WHERE user_id=#{owner} AND id>#{after} ORDER BY id LIMIT #{limit}")List<Row> list(@Param("owner")long owner,@Param("after")long after,@Param("limit")int limit);
    @Select("SELECT COUNT(*) FROM claim_comparison_jobs WHERE user_id=#{owner} AND state IN ('PENDING','RUNNING','BUDGET_WAIT')")int active(long owner);
    @Insert("""
        INSERT INTO claim_comparison_jobs(user_id,video_a,video_b,video_c,video_d,request_key,request_fingerprint,input_hash,pricing_hash,input_json,algorithm_version,due_at,created_at,updated_at)
        VALUES(#{owner},#{a},#{b},#{c},#{d},#{key},#{requestHash},#{inputHash},#{pricingHash},#{input},#{version},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        """)void insert(NewJob row);
    @Select("SELECT LAST_INSERT_ID()")long inserted();
    @Select("SELECT "+com.fragpicker.knowledge.claim.ClaimMapper.FIELDS+" FROM knowledge_claims WHERE user_id=#{owner} AND fragment_id=#{video} AND hidden=FALSE ORDER BY id DESC LIMIT 30")
    List<com.fragpicker.knowledge.claim.ClaimMapper.Row> candidates(@Param("owner")long owner,@Param("video")long video);
    @Select("""
        SELECT j.id,j.user_id FROM claim_comparison_jobs j JOIN users u ON u.id=j.user_id AND u.enabled=TRUE
        WHERE (j.state IN ('PENDING','BUDGET_WAIT') AND j.due_at<=UTC_TIMESTAMP(3) AND j.lease_token IS NULL)
           OR (j.state='RUNNING' AND j.lease_expires_at<=UTC_TIMESTAMP(3)) ORDER BY j.due_at,j.id LIMIT 1
        """)Ref next();
    @Update("""
        UPDATE claim_comparison_jobs SET state='RUNNING',lease_token=#{token},lease_expires_at=TIMESTAMPADD(SECOND,#{seconds},UTC_TIMESTAMP(3)),
            error_code=NULL,revision=revision+1,updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{owner} AND id=#{id}
        """)int claim(@Param("owner")long owner,@Param("id")long id,@Param("token")String token,@Param("seconds")long seconds);
    @Update("""
        UPDATE claim_comparison_jobs SET state=#{state},error_code=#{error},lease_token=NULL,lease_expires_at=NULL,
            due_at=#{due},revision=revision+1,updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{owner} AND id=#{id}
        """)int stop(@Param("owner")long owner,@Param("id")long id,@Param("state")String state,@Param("error")String error,@Param("due")LocalDateTime due);
    @Update("""
        UPDATE claim_comparison_jobs SET state='UNKNOWN',error_code='CALL_OUTCOME_UNKNOWN',revision=revision+1,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{owner} AND id=#{id} AND call_state='STARTED'
        """)int unknown(@Param("owner")long owner,@Param("id")long id);
    @Select("""
        SELECT id FROM claim_comparison_jobs WHERE user_id=#{userId} AND id=#{id} AND state='RUNNING' AND call_state='NOT_STARTED'
        AND lease_token=#{token} AND lease_expires_at>UTC_TIMESTAMP(3) FOR UPDATE
        """)Long validAdmission(CompareLease lease);
    @Select("SELECT pricing_hash FROM claim_comparison_jobs WHERE user_id=#{userId} AND id=#{id}")String pricing(CompareLease lease);
    @Update("""
        UPDATE claim_comparison_jobs SET call_state='STARTED',usage_id=#{usage},model=#{model},revision=revision+1,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{lease.userId} AND id=#{lease.id} AND lease_token=#{lease.token} AND state='RUNNING' AND call_state='NOT_STARTED'
        """)int admitted(@Param("lease")CompareLease lease,@Param("usage")long usage,@Param("model")String model);
    @Update("""
        UPDATE claim_comparison_jobs SET call_state='RESPONSE_SAVED',response_text=#{response},state='RUNNING',error_code=NULL,
            lease_expires_at=TIMESTAMPADD(SECOND,#{seconds},UTC_TIMESTAMP(3)),revision=revision+1,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{lease.userId} AND id=#{lease.id} AND lease_token=#{lease.token} AND call_state='STARTED' AND state IN ('RUNNING','UNKNOWN')
        """)int response(@Param("lease")CompareLease lease,@Param("response")String response,@Param("seconds")long seconds);
    @Update("""
        UPDATE claim_comparison_jobs SET state='SUCCEEDED',report_json=#{report},lease_token=NULL,lease_expires_at=NULL,error_code=NULL,
            revision=revision+1,updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{lease.userId} AND id=#{lease.id} AND lease_token=#{lease.token} AND state='RUNNING' AND call_state='RESPONSE_SAVED'
        """)int complete(@Param("lease")CompareLease lease,@Param("report")String report);
    @Update("""
        UPDATE claim_comparison_jobs SET state=#{state},error_code=#{error},local_attempts=local_attempts+1,lease_token=NULL,lease_expires_at=NULL,
            due_at=TIMESTAMPADD(SECOND,10,UTC_TIMESTAMP(3)),revision=revision+1,updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{lease.userId} AND id=#{lease.id} AND lease_token=#{lease.token} AND state='RUNNING' AND call_state='RESPONSE_SAVED'
        """)int localFailure(@Param("lease")CompareLease lease,@Param("state")String state,@Param("error")String error);
    @Update("UPDATE claim_comparison_jobs SET pricing_hash=#{pricing},local_attempts=0,state='PENDING',error_code=NULL,due_at=UTC_TIMESTAMP(3),lease_token=NULL,lease_expires_at=NULL,revision=revision+1,updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{owner} AND id=#{id}")
    int resume(@Param("owner")long owner,@Param("id")long id,@Param("pricing")String pricing);
    @Update("UPDATE claim_comparison_jobs SET due_at=#{now} WHERE user_id=#{owner} AND state='BUDGET_WAIT' AND call_state='NOT_STARTED'")int wake(@Param("owner")long owner,@Param("now")LocalDateTime now);
}
