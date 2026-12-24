package com.fragpicker.review.chat;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ChatReviewMapper {
    record Row(long turnId,long fragmentId,Long segmentId,String protocolVersion,String contextJson,String responseJson) {
        @Override public String toString(){return "ChatReviewRow[REDACTED]";}
    }
    record Approval(long draftIndex,long cardId){}
    @Select("SELECT id FROM chat_turns WHERE user_id=#{owner} AND session_id=#{session} AND id=#{turn} AND state='COMPLETED'")
    Long owned(@Param("owner")long owner,@Param("session")long session,@Param("turn")long turn);
    @Select("SELECT turn_id,fragment_id,segment_id,protocol_version,CAST(context_json AS CHAR) context_json,CAST(response_json AS CHAR) response_json FROM chat_review_drafts WHERE user_id=#{owner} AND turn_id=#{turn}")
    Row get(@Param("owner")long owner,@Param("turn")long turn);
    @Select("SELECT turn_id FROM chat_review_drafts WHERE user_id=#{owner} AND turn_id=#{turn}")
    Long present(@Param("owner")long owner,@Param("turn")long turn);
    @Insert("INSERT INTO chat_review_drafts(turn_id,user_id,fragment_id,segment_id,protocol_version,context_json,response_json,created_at) VALUES(#{turn},#{owner},#{video},#{segment},#{version},#{context},#{response},UTC_TIMESTAMP(3))")
    void insert(@Param("owner")long owner,@Param("turn")long turn,@Param("video")long video,@Param("segment")Long segment,@Param("version")String version,@Param("context")String context,@Param("response")String response);
    @Update("UPDATE chat_review_drafts SET segment_id=#{segment} WHERE user_id=#{owner} AND turn_id=#{turn} AND (segment_id IS NULL OR segment_id=#{segment})")
    int bindSegment(@Param("owner")long owner,@Param("turn")long turn,@Param("segment")long segment);
    @Select("SELECT draft_index,card_id FROM chat_review_approvals WHERE user_id=#{owner} AND turn_id=#{turn} ORDER BY draft_index")
    List<Approval> approvals(@Param("owner")long owner,@Param("turn")long turn);
    @Select("SELECT card_id FROM chat_review_approvals WHERE user_id=#{owner} AND turn_id=#{turn} AND draft_index=#{index}")
    Long approved(@Param("owner")long owner,@Param("turn")long turn,@Param("index")long index);
    @Insert("INSERT INTO chat_review_approvals(turn_id,draft_index,user_id,request_id,card_id,payload_hash,created_at) VALUES(#{turn},#{index},#{owner},#{request},#{card},#{hash},UTC_TIMESTAMP(3))")
    void approve(@Param("owner")long owner,@Param("turn")long turn,@Param("index")long index,@Param("request")String request,@Param("card")long card,@Param("hash")String hash);
}
