package com.fragpicker.review;

import org.apache.ibatis.annotations.*;

@Mapper
public interface ReviewCardContentMapper {
    @Insert("INSERT INTO review_card_content(card_id,user_id,kind,content_json) VALUES(#{card},#{owner},#{kind},#{content})")
    int insert(@Param("owner")long owner,@Param("card")long card,@Param("kind")String kind,@Param("content")String content);
    @Update("UPDATE review_card_content SET content_json=#{content} WHERE user_id=#{owner} AND card_id=#{card}")
    int update(@Param("owner")long owner,@Param("card")long card,@Param("content")String content);
    @Delete("DELETE FROM review_card_content WHERE user_id=#{owner} AND card_id=#{card}")
    int remove(@Param("owner")long owner,@Param("card")long card);
}
