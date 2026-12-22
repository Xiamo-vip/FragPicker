package com.fragpicker.review;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.*;

@Mapper
public interface FeynmanGenerationMapper {
    record Ref(long id,long userId){}
    record Row(long id,long userId,long segmentId,long fragmentId,String requestKey,String inputHash,String pricingHash,String inputJson,
               String algorithmVersion,String state,String callState,LocalDateTime dueAt,String leaseToken,LocalDateTime leaseExpiresAt,
               String responseText,String errorCode,long revision,LocalDateTime createdAt,LocalDateTime updatedAt,Long usageId,String model){
        @Override public String toString(){return "FeynmanGenerationJob[id="+id+",state="+state+"]";}
    }
    String FIELDS="id,user_id,segment_id,fragment_id,request_key,input_hash,pricing_hash,CAST(input_json AS CHAR) AS input_json,algorithm_version,state,call_state,due_at,lease_token,lease_expires_at,response_text,error_code,revision,created_at,updated_at,usage_id,model";
    @Select("SELECT UTC_TIMESTAMP(3)") LocalDateTime now();
    @Select("SELECT "+FIELDS+" FROM feynman_generation_jobs WHERE user_id=#{owner} AND id=#{id}") Row get(@Param("owner")long owner,@Param("id")long id);
    @Select("SELECT "+FIELDS+" FROM feynman_generation_jobs WHERE user_id=#{owner} AND id=#{id} FOR UPDATE") Row lock(@Param("owner")long owner,@Param("id")long id);
    @Select("SELECT "+FIELDS+" FROM feynman_generation_jobs WHERE user_id=#{owner} AND request_key=#{key}") Row prior(@Param("owner")long owner,@Param("key")String key);
    @Select("SELECT COUNT(*) FROM feynman_generation_jobs WHERE user_id=#{owner} AND state IN ('PENDING','RUNNING','BUDGET_WAIT')") int active(long owner);
    @Insert("""
        INSERT INTO feynman_generation_jobs(user_id,segment_id,fragment_id,request_key,input_hash,pricing_hash,input_json,algorithm_version,due_at,created_at,updated_at)
        VALUES(#{owner},#{p.segmentId},#{p.fragmentId},#{key},#{p.inputFingerprint},#{price},#{input},#{p.version},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        """) void insert(@Param("owner")long owner,@Param("key")String key,@Param("p")FeynmanPreviewService.Preview preview,@Param("price")String price,@Param("input")String input);
    @Select("""
        SELECT id,user_id FROM feynman_generation_jobs
        WHERE (state IN ('PENDING','BUDGET_WAIT') AND due_at<=UTC_TIMESTAMP(3)) OR (state='RUNNING' AND lease_expires_at<=UTC_TIMESTAMP(3))
        ORDER BY due_at,id LIMIT 1
        """) Ref next();
    @Update("""
        UPDATE feynman_generation_jobs SET state='RUNNING',lease_token=#{token},lease_expires_at=TIMESTAMPADD(SECOND,600,UTC_TIMESTAMP(3)),
            revision=revision+1,updated_at=UTC_TIMESTAMP(3),error_code=NULL WHERE user_id=#{owner} AND id=#{id}
        """) int claim(@Param("owner")long owner,@Param("id")long id,@Param("token")String token);
    @Update("""
        UPDATE feynman_generation_jobs SET state=#{state},error_code=#{error},lease_token=NULL,lease_expires_at=NULL,
            revision=revision+1,updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{owner} AND id=#{id}
        """) int stop(@Param("owner")long owner,@Param("id")long id,@Param("state")String state,@Param("error")String error);
    @Update("""
        UPDATE feynman_generation_jobs SET state='BUDGET_WAIT',due_at=#{due},error_code=#{code},lease_token=NULL,lease_expires_at=NULL,
            revision=revision+1,updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{owner} AND id=#{id} AND call_state='NOT_STARTED'
        """) int defer(@Param("owner")long owner,@Param("id")long id,@Param("due")LocalDateTime due,@Param("code")String code);
    @Update("""
        UPDATE feynman_generation_jobs SET call_state='STARTED',usage_id=#{usage},model=#{model},revision=revision+1,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{lease.owner} AND id=#{lease.id} AND state='RUNNING' AND call_state='NOT_STARTED'
            AND lease_token=#{lease.token} AND lease_expires_at>UTC_TIMESTAMP(3)
            AND EXISTS(SELECT 1 FROM model_usage u WHERE u.id=#{usage} AND u.user_id=#{lease.owner} AND u.purpose='FEYNMAN_FEEDBACK' AND u.state='STARTED')
        """) int admitted(@Param("lease")FeynmanGenerationQueue.Lease lease,@Param("usage")long usage,@Param("model")String model);
    @Update("""
        UPDATE feynman_generation_jobs SET call_state='RESPONSE_SAVED',response_text=#{text},lease_expires_at=TIMESTAMPADD(SECOND,600,UTC_TIMESTAMP(3)),
            revision=revision+1,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{lease.owner} AND id=#{lease.id} AND state='RUNNING' AND call_state='STARTED' AND lease_token=#{lease.token} AND usage_id IS NOT NULL
        """) int response(@Param("lease")FeynmanGenerationQueue.Lease lease,@Param("text")String text);
    @Update("UPDATE feynman_generation_jobs SET due_at=#{now},updated_at=#{now},revision=revision+1 WHERE user_id=#{owner} AND state='BUDGET_WAIT' AND call_state='NOT_STARTED'")
    int wake(@Param("owner")long owner,@Param("now")LocalDateTime now);
    @Select("""
        SELECT u.id,u.user_id FROM model_usage u WHERE u.purpose='FEYNMAN_FEEDBACK' AND u.state='STARTED'
            AND u.created_at<=TIMESTAMPADD(MINUTE,-10,UTC_TIMESTAMP(3))
            AND NOT EXISTS(SELECT 1 FROM feynman_generation_jobs j WHERE j.usage_id=u.id AND j.state='RUNNING' AND j.lease_expires_at>UTC_TIMESTAMP(3))
        ORDER BY u.id LIMIT 10
        """) java.util.List<Ref> interruptedUsage();
    @Select("SELECT "+FIELDS+" FROM feynman_generation_jobs WHERE user_id=#{owner} AND id>#{after} ORDER BY id LIMIT #{limit}")
    java.util.List<Row> page(@Param("owner")long owner,@Param("after")long after,@Param("limit")int limit);
}
