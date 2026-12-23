package com.fragpicker.sync;

import com.fragpicker.common.api.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SyncIdentityServiceTest {
    private final SyncIdentityMapper data=mock(SyncIdentityMapper.class);
    private final SyncIdentityService identity=new SyncIdentityService(data);
    private final String id="10000000-0000-4000-8000-000000000001";
    @Test void identityIsReadFromTheDatabaseRatherThanGeneratedOrCached(){when(data.current()).thenReturn(id,"20000000-0000-4000-8000-000000000001");assertThat(identity.current()).isEqualTo(id);assertThat(identity.current()).isNotEqualTo(id);verify(data,times(2)).current();}
    @Test void invalidOrMissingStoredIdentityHasNoFallback(){for(String value:new String[]{null,"bad",id.toUpperCase().replace("10000000","ABCDEF00")}){when(data.current()).thenReturn(value);assertThatThrownBy(identity::current).isInstanceOf(IllegalStateException.class);}}
    @Test void legacyCallsDoNotPretendToHaveAnInstanceBinding(){identity.requireExpected(null);identity.requireForWrite(null);verifyNoInteractions(data);}
    @Test void writeRequiresExactCanonicalIdentityAndUsesSharedLock(){when(data.shared()).thenReturn(id);identity.requireForWrite(id);verify(data).shared();for(String value:new String[]{"",id+", "+id," "+id,"not-a-uuid"})assertThatThrownBy(()->identity.requireForWrite(value)).isInstanceOfSatisfying(ApiException.class,e->{assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);assertThat(e.code()).isEqualTo("SYNC_INSTANCE_INVALID");});assertThatThrownBy(()->identity.requireForWrite("20000000-0000-4000-8000-000000000001")).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("SYNC_INSTANCE_CHANGED"));}
}
