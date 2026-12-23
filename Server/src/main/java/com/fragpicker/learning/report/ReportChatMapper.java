package com.fragpicker.learning.report;

import java.time.LocalDate;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ReportChatMapper {
    record Row(long turnId,long userId,long reportId,long reportRevision,String periodKind,LocalDate anchorDate,
        String factsFingerprint,String inputFingerprint,String pricingFingerprint,String intentHash,String algorithmVersion){
        @Override public String toString(){return "ReportChatContext[REDACTED]";}
    }
    @Select("SELECT turn_id,user_id,report_id,report_revision,period_kind,anchor_date,facts_fingerprint,input_fingerprint,pricing_fingerprint,intent_hash,algorithm_version FROM report_chat_contexts WHERE user_id=#{owner} AND turn_id=#{turn}")
    Row get(@Param("owner")long owner,@Param("turn")long turn);
    @Select("SELECT report_interpretation FROM chat_turns WHERE user_id=#{owner} AND id=#{turn}")
    Boolean required(@Param("owner")long owner,@Param("turn")long turn);
    @Insert("""
        INSERT INTO report_chat_contexts(turn_id,user_id,report_id,report_revision,period_kind,anchor_date,facts_fingerprint,input_fingerprint,pricing_fingerprint,intent_hash,algorithm_version,created_at)
        VALUES(#{r.turnId},#{r.userId},#{r.reportId},#{r.reportRevision},#{r.periodKind},#{r.anchorDate},#{r.factsFingerprint},#{r.inputFingerprint},#{r.pricingFingerprint},#{r.intentHash},#{r.algorithmVersion},UTC_TIMESTAMP(3))
        """) int insert(@Param("r")Row row);
    @Update("UPDATE chat_turns SET report_interpretation=TRUE WHERE user_id=#{owner} AND id=#{turn} AND state='RUNNING' AND report_interpretation=FALSE")
    int mark(@Param("owner")long owner,@Param("turn")long turn);
}
