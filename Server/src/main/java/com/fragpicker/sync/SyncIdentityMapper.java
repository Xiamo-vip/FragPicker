package com.fragpicker.sync;

import org.apache.ibatis.annotations.*;
import org.springframework.context.annotation.Profile;

@Mapper @Profile("database")
public interface SyncIdentityMapper {
    @Select("SELECT instance_id FROM server_instance WHERE id=1") String current();
    @Select("SELECT instance_id FROM server_instance WHERE id=1 FOR SHARE") String shared();
}
