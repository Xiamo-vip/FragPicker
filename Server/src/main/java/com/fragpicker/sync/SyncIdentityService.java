package com.fragpicker.sync;

import com.fragpicker.common.api.ApiException;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Stable logical-database identity, not a credential; never generated per JVM or repaired on reads. */
@Service @Profile("database")
public class SyncIdentityService {
    public static final String HEADER="X-FragPicker-Instance";
    public static final String VERSION="SERVER_IDENTITY_V1";
    private final SyncIdentityMapper data;
    public SyncIdentityService(SyncIdentityMapper data){this.data=data;}
    public String current(){return validStored(data.current());}
    public void requireExpected(String expected){if(expected!=null)match(expected,data.current());}
    /** Shared row lock and metadata lock survive until the enclosing scoring transaction commits. */
    public void requireForWrite(String expected){if(expected!=null){validateExpected(expected);match(expected,data.shared());}}
    private static void match(String expected,String actual){validateExpected(expected);if(!expected.equals(validStored(actual)))throw new ApiException(HttpStatus.CONFLICT,"SYNC_INSTANCE_CHANGED","服务器资料实例已变化，请保留离线记录并重新核对来源");}
    private static void validateExpected(String value){if(!canonical(value))throw new ApiException(HttpStatus.BAD_REQUEST,"SYNC_INSTANCE_INVALID","请核对服务器实例标识");}
    private static String validStored(String value){if(!canonical(value))throw new IllegalStateException("Server instance identity unavailable");return value;}
    private static boolean canonical(String value){return value!=null && value.length()==36 && value.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}") && UUID.fromString(value).toString().equals(value);}
}
