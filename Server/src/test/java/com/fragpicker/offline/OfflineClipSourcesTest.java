package com.fragpicker.offline;
import com.fragpicker.ingestion.*;
import com.fragpicker.integration.oss.*;
import com.fragpicker.integration.visual.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
class OfflineClipSourcesTest {
 final OfflineClipSources.Data data=mock(OfflineClipSources.Data.class);
 final StoredMediaMapper media=mock(StoredMediaMapper.class);
 @SuppressWarnings("unchecked") final ObjectProvider<OssMediaStorage> storage=mock(ObjectProvider.class);
 @SuppressWarnings("unchecked") final ObjectProvider<ClipClient> clients=mock(ObjectProvider.class);
 final OfflineClipSources reader=new OfflineClipSources(data,media,storage,clients);
 final OfflinePackageProtocol.Selection selection=new OfflinePackageProtocol.Selection(7,false,List.of(11L));
 void source(){when(data.source(1,7,11)).thenReturn(new OfflineClipSources.Segment(11,3,400,1400,1));when(media.find(3,1,MediaKind.VIDEO)).thenReturn(new StoredMediaRecord(3,1,MediaKind.VIDEO,"private-bucket","users/1/fragments/3/video/"+"a".repeat(64),100,"a".repeat(64),"video/mp4"));}
 @Test void emptyLegacyDoesNotTouchMedia(){assertThat(reader.capture(1,new OfflinePackageProtocol.Selection(7,false))).isEmpty();verifyNoInteractions(data,media,storage,clients);}
 @Test void missingOwnershipOrTopicMembershipDoesNotReadMedia(){assertThatThrownBy(()->reader.capture(1,selection)).hasMessageContaining("专题");verifyNoInteractions(media,storage,clients);}
 @Test void bindsRangeRevisionAndSourceWithoutNetwork(){source();var b=reader.capture(1,selection).getFirst();assertThat(b.segment().startMs()).isEqualTo(400);assertThat(OfflineClipSources.publicSources(List.of(b)).getFirst().sourceSha256()).isEqualTo("a".repeat(64));assertThat(b.toString()).doesNotContain("private-bucket");verifyNoInteractions(storage,clients);}
 @Test void sourceIdentityAndObjectKeyAreCheckedBeforeRead(){source();when(media.find(3,1,MediaKind.VIDEO)).thenReturn(new StoredMediaRecord(3,2,MediaKind.VIDEO,"private-bucket","users/2/fragments/3/video/"+"a".repeat(64),100,"a".repeat(64),"video/mp4"));assertThatThrownBy(()->reader.capture(1,selection)).isInstanceOf(RuntimeException.class);verifyNoInteractions(storage,clients);}
 @Test void cancellationDoesNotDownload(){source();var b=reader.capture(1,selection).getFirst();assertThatThrownBy(()->reader.render(1,selection,b,()->false)).isInstanceOf(RuntimeException.class);verifyNoInteractions(storage,clients);}
 @Test void changedBindingDoesNotDownload(){source();var b=reader.capture(1,selection).getFirst();when(data.source(1,7,11)).thenReturn(new OfflineClipSources.Segment(11,3,400,1400,2));assertThatThrownBy(()->reader.render(1,selection,b,()->true)).isInstanceOf(RuntimeException.class);verifyNoInteractions(storage,clients);}
 @Test void invalidRangeDoesNotReadMedia(){when(data.source(1,7,11)).thenReturn(new OfflineClipSources.Segment(11,3,0,120001,1));assertThatThrownBy(()->reader.capture(1,selection)).isInstanceOf(RuntimeException.class);verifyNoInteractions(media,storage,clients);}
}
