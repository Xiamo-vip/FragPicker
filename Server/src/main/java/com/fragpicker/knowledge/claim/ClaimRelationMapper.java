package com.fragpicker.knowledge.claim;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ClaimRelationMapper {
    record Row(long id,long userId,long claimA,long claimB,String basisA,String basisB,String kind,String explanation,
        String originalKind,String originalExplanation,String model,String algorithmVersion,boolean userModified,boolean reviewed,boolean hidden,
        long revision,LocalDateTime createdAt,LocalDateTime updatedAt){@Override public String toString(){return "ClaimRelation[id="+id+"]";}}
    String FIELDS="id,user_id,claim_a,claim_b,CAST(basis_a AS CHAR) AS basis_a,CAST(basis_b AS CHAR) AS basis_b,kind,explanation,original_kind,original_explanation,model,algorithm_version,user_modified,reviewed,hidden,revision,created_at,updated_at";
    @Select("<script>SELECT "+ClaimMapper.FIELDS+" FROM knowledge_claims WHERE user_id=#{owner} AND fragment_id != #{video} AND hidden=FALSE " + """
        <if test="videos != null and !videos.isEmpty()">AND fragment_id IN <foreach collection="videos" item="v" open="(" separator="," close=")">#{v}</foreach></if>
        ORDER BY id DESC LIMIT 200</script>
        """) List<ClaimMapper.Row> candidates(@Param("owner")long owner,@Param("video")long video,@Param("videos")List<Long> videos);
    @Select("SELECT "+FIELDS+" FROM claim_relations WHERE user_id=#{owner} AND id=#{id}") Row get(@Param("owner")long owner,@Param("id")long id);
    @Select("SELECT "+FIELDS+" FROM claim_relations WHERE user_id=#{owner} AND claim_a=#{a} AND claim_b=#{b}")
    Row pair(@Param("owner")long owner,@Param("a")long a,@Param("b")long b);
    @Select("<script>SELECT "+FIELDS+" FROM claim_relations WHERE user_id=#{owner} AND id>#{after} " + """
        <if test="!includeHidden">AND hidden=FALSE</if>
        <if test="kind != null">AND kind=#{kind}</if>
        <if test="video != null">AND EXISTS(SELECT 1 FROM knowledge_claims c WHERE c.user_id=#{owner} AND c.fragment_id=#{video} AND c.id IN (claim_a,claim_b))</if>
        <if test="other != null">AND EXISTS(SELECT 1 FROM knowledge_claims c WHERE c.user_id=#{owner} AND c.fragment_id=#{other} AND c.id IN (claim_a,claim_b))</if>
        ORDER BY id LIMIT #{limit}</script>
        """) List<Row> page(@Param("owner")long owner,@Param("video")Long video,@Param("other")Long other,@Param("kind")String kind,@Param("after")long after,@Param("limit")int limit,@Param("includeHidden")boolean includeHidden);
    @Insert("""
        INSERT INTO claim_relations(user_id,claim_a,claim_b,basis_a,basis_b,kind,explanation,original_kind,original_explanation,model,algorithm_version,created_at,updated_at)
        VALUES(#{owner},#{a},#{b},#{basisA},#{basisB},#{kind},#{explanation},#{kind},#{explanation},#{model},'SEMANTIC_CANDIDATE_V1',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        """) void insert(@Param("owner")long owner,@Param("a")long a,@Param("b")long b,@Param("basisA")String basisA,@Param("basisB")String basisB,
            @Param("kind")String kind,@Param("explanation")String explanation,@Param("model")String model);
    @Update("""
        UPDATE claim_relations SET basis_a=#{basisA},basis_b=#{basisB},kind=#{kind},explanation=#{explanation},original_kind=#{kind},original_explanation=#{explanation},
            model=#{model},algorithm_version='SEMANTIC_CANDIDATE_V1',reviewed=FALSE,revision=revision+1,updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{owner} AND id=#{id} AND user_modified=FALSE
        """) int refresh(@Param("owner")long owner,@Param("id")long id,@Param("basisA")String basisA,@Param("basisB")String basisB,@Param("kind")String kind,@Param("explanation")String explanation,@Param("model")String model);
    @Update("UPDATE claim_relations SET algorithm_version=#{version} WHERE user_id=#{owner} AND claim_a=#{a} AND claim_b=#{b} AND user_modified=FALSE")
    int selectedVersion(@Param("owner")long owner,@Param("a")long a,@Param("b")long b,@Param("version")String version);
    @Update("""
        UPDATE claim_relations SET kind=#{kind},explanation=#{explanation},reviewed=#{reviewed},hidden=#{hidden},user_modified=TRUE,revision=revision+1,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{owner} AND id=#{id} AND revision=#{revision}
        """) int edit(@Param("owner")long owner,@Param("id")long id,@Param("revision")long revision,@Param("kind")String kind,@Param("explanation")String explanation,@Param("reviewed")boolean reviewed,@Param("hidden")boolean hidden);
    @Update("UPDATE fragment_knowledge SET claim_comparison_json=#{json},claim_compared_at=UTC_TIMESTAMP(3) WHERE user_id=#{owner} AND fragment_id=#{video}")
    int metadata(@Param("owner")long owner,@Param("video")long video,@Param("json")String json);
}
