package com.fragpicker.usage;

import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface UsageMapper {
    // CLAIM_COMPARE receipts retain this compatible shape; the owned durable job holds its usage_id link.
    record Budget(long userId,boolean enabled,int dailyCallLimit,BigDecimal dailyCostLimit,String currency,String pricingFingerprint,boolean blocked,long revision) {}
    record Entry(long id,long userId,Long fragmentId,Long digestId,Long chatTurnId,Integer chatRound,String requestKey,String purpose,String model,LocalDate businessDate,String state,
        long inputBytes,int inputCap,int outputCap,Long inputTokens,Long outputTokens,BigDecimal inputRate,BigDecimal outputRate,String currency,
        BigDecimal reservedCost,BigDecimal estimatedCost,Long elapsedMs,String reason,LocalDateTime createdAt,LocalDateTime completedAt) {}
    record Totals(long admitted,long unpriced,long currencies,String currency,BigDecimal committed) {}
    record Day(LocalDate businessDate,String currency,long admittedCalls,long reportedCalls,long unresolvedCalls,long unpricedCalls,
        long reportedInputTokens,long reportedOutputTokens,BigDecimal knownEstimatedCost,BigDecimal heldReserve,long elapsedMs) {}
    String FIELDS="id,user_id,fragment_id,digest_id,chat_turn_id,chat_round,request_key,purpose,model,business_date,state,input_bytes,input_cap,output_cap,input_tokens,output_tokens,input_rate,output_rate,currency,reserved_cost,estimated_cost,elapsed_ms,reason,created_at,completed_at";
    @Select("SELECT user_id,enabled,daily_call_limit,daily_cost_limit,currency,pricing_fingerprint,blocked,revision FROM model_budgets WHERE user_id=#{owner}") Budget budget(long owner);
    @Insert("INSERT INTO model_budgets(user_id,currency,pricing_fingerprint,created_at,updated_at) VALUES(#{owner},#{currency},#{fingerprint},#{now},#{now})")
    void insertBudget(@Param("owner")long owner,@Param("currency")String currency,@Param("fingerprint")String fingerprint,@Param("now")LocalDateTime now);
    @Update("""
        UPDATE model_budgets SET enabled=#{enabled},daily_call_limit=#{calls},daily_cost_limit=#{cost},currency=#{currency},
        pricing_fingerprint=#{fingerprint},blocked=FALSE,revision=revision+1,updated_at=#{now} WHERE user_id=#{owner}
        """)
    int updateBudget(@Param("owner")long owner,@Param("enabled")boolean enabled,@Param("calls")int calls,@Param("cost")BigDecimal cost,
        @Param("currency")String currency,@Param("fingerprint")String fingerprint,@Param("now")LocalDateTime now);
    @Update("UPDATE model_budgets SET blocked=TRUE,revision=revision+1,updated_at=#{now} WHERE user_id=#{owner} AND enabled=TRUE AND blocked=FALSE")
    int block(@Param("owner")long owner,@Param("now")LocalDateTime now);
    @Select("SELECT id FROM fragments WHERE user_id=#{owner} AND id=#{video}") Long source(@Param("owner")long owner,@Param("video")long video);
    @Select("""
        SELECT id FROM ingestion_jobs WHERE id=#{jobId} AND user_id=#{userId} AND fragment_id=#{fragmentId}
        AND stage='KNOWLEDGE_ENRICHING' AND version=#{version} AND lease_owner=#{owner}
        AND lease_expires_at>UTC_TIMESTAMP(3) FOR UPDATE
        """) Long validLease(com.fragpicker.knowledge.EnrichmentLease lease);
    @Insert("""
        INSERT INTO model_usage(user_id,fragment_id,digest_id,chat_turn_id,chat_round,request_key,purpose,model,business_date,input_bytes,input_cap,output_cap,input_rate,output_rate,currency,reserved_cost,created_at)
        VALUES(#{owner},#{video},#{digest},#{turn},#{round},#{key},#{purpose},#{quote.model},#{day},#{bytes},#{quote.inputTokenCeiling},#{quote.outputTokenCeiling},
            #{quote.inputPerMillion},#{quote.outputPerMillion},#{quote.currency},#{quote.perRequestReserve},#{now})
        """)
    void start(@Param("owner")long owner,@Param("video")Long video,@Param("digest")Long digest,@Param("turn")Long turn,@Param("round")Integer round,@Param("purpose")String purpose,@Param("key")String key,@Param("quote")UsageProperties.Quote quote,
        @Param("day")LocalDate day,@Param("bytes")long bytes,@Param("now")LocalDateTime now);
    @Select("SELECT LAST_INSERT_ID()") long inserted();
    @Select("SELECT "+FIELDS+" FROM model_usage WHERE user_id=#{owner} AND id=#{id}") Entry get(@Param("owner")long owner,@Param("id")long id);
    @Update("""
        UPDATE model_usage SET state=#{state},input_tokens=#{input},output_tokens=#{output},estimated_cost=#{cost},elapsed_ms=#{elapsed},reason=#{reason},completed_at=#{now}
        WHERE user_id=#{owner} AND id=#{id} AND state=#{previous}
        """)
    int finish(@Param("owner")long owner,@Param("id")long id,@Param("previous")String previous,@Param("state")String state,@Param("input")Long input,@Param("output")Long output,
        @Param("cost")BigDecimal cost,@Param("elapsed")long elapsed,@Param("reason")String reason,@Param("now")LocalDateTime now);
    @Select("""
        SELECT COUNT(*) AS admitted,COALESCE(SUM(reserved_cost IS NULL),0) AS unpriced,COUNT(DISTINCT currency) AS currencies,MIN(currency) AS currency,
        COALESCE(SUM(CASE WHEN state IN ('STARTED','UNKNOWN') THEN reserved_cost ELSE estimated_cost END),0) AS committed
        FROM model_usage WHERE user_id=#{owner} AND business_date=#{day}
        """) Totals totals(@Param("owner")long owner,@Param("day")LocalDate day);
    @Select("""
        SELECT business_date,currency,COUNT(*) AS admitted_calls,COALESCE(SUM(state IN ('REPORTED','OVERRUN')),0) AS reported_calls,
        COALESCE(SUM(state IN ('STARTED','UNKNOWN')),0) AS unresolved_calls,COALESCE(SUM(reserved_cost IS NULL),0) AS unpriced_calls,
        COALESCE(SUM(input_tokens),0) AS reported_input_tokens,COALESCE(SUM(output_tokens),0) AS reported_output_tokens,
        COALESCE(SUM(estimated_cost),0) AS known_estimated_cost,
        COALESCE(SUM(CASE WHEN state IN ('STARTED','UNKNOWN') THEN reserved_cost ELSE 0 END),0) AS held_reserve,COALESCE(SUM(elapsed_ms),0) AS elapsed_ms
        FROM model_usage WHERE user_id=#{owner} AND business_date BETWEEN #{from} AND #{to} GROUP BY business_date,currency ORDER BY business_date,currency
        """) List<Day> days(@Param("owner")long owner,@Param("from")LocalDate from,@Param("to")LocalDate to);
    @Select("SELECT "+FIELDS+" FROM model_usage WHERE user_id=#{owner} AND business_date BETWEEN #{from} AND #{to} AND id>#{after} ORDER BY id LIMIT #{limit}")
    List<Entry> list(@Param("owner")long owner,@Param("from")LocalDate from,@Param("to")LocalDate to,@Param("after")long after,@Param("limit")int limit);
    @Update("UPDATE ingestion_jobs SET next_attempt_at=#{now} WHERE user_id=#{owner} AND stage='KNOWLEDGE_PENDING' AND (LEFT(error_code,10)='AI_BUDGET_' OR error_code='AI_USAGE_UNAVAILABLE')")
    int wake(@Param("owner")long owner,@Param("now")LocalDateTime now);
    @Select("""
        SELECT id FROM daily_digests WHERE id=#{id} AND user_id=#{userId} AND business_date=#{date}
        AND status='RUNNING' AND working_revision=#{revision} AND lease_token=#{token}
        AND lease_expires_at>UTC_TIMESTAMP(3) AND working_source_hash IS NOT NULL AND in_flight_hash IS NULL FOR UPDATE
        """) Long validDigest(com.fragpicker.digest.DigestLease lease);
    @Update("UPDATE daily_digests SET in_flight_hash=#{hash} WHERE id=#{lease.id} AND user_id=#{lease.userId} AND lease_token=#{lease.token} AND in_flight_hash IS NULL")
    int beginDigest(@Param("lease")com.fragpicker.digest.DigestLease lease,@Param("hash")String hash);
    @Update("""
        UPDATE daily_digests SET next_run_at=#{now} WHERE user_id=#{owner} AND status='BUDGET_WAIT'
        AND lease_token IS NULL AND in_flight_hash IS NULL AND (LEFT(error_code,10)='AI_BUDGET_' OR error_code='AI_USAGE_UNAVAILABLE')
        """) int wakeDigests(@Param("owner")long owner,@Param("now")LocalDateTime now);
    @Select("""
        SELECT t.id FROM chat_turns t JOIN users u ON u.id=t.user_id
        WHERE t.id=#{id} AND t.session_id=#{sessionId} AND t.user_id=#{userId}
        AND t.state='RUNNING' AND t.lease_token=#{leaseToken} AND t.auth_version=#{authVersion}
        AND t.auth_version=u.token_version AND t.lease_expires_at>UTC_TIMESTAMP(3) FOR UPDATE
        """) Long validChat(com.fragpicker.chat.persistence.StoredChatTurn turn);
    @Select("SELECT COUNT(*) FROM model_usage WHERE user_id=#{owner} AND chat_turn_id=#{turn}")
    int chatRounds(@Param("owner")long owner,@Param("turn")long turn);
}
