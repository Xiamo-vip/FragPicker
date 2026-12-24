package com.fragpicker.offline;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.fragpicker.export.*;
import com.fragpicker.ingestion.StoredMediaRecord;
import com.fragpicker.integration.oss.*;
import com.fragpicker.integration.visual.ClipClient;
import java.time.*;import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
class OfflineClipCodecTest {
 final ObjectMapper json=new ObjectMapper();
 final OfflinePackageSettings settings=new OfflinePackageSettings(false,Duration.ofSeconds(5),Duration.ofMinutes(5),Duration.ofDays(7),200,2048,16777216,67108864,5);
 @SuppressWarnings("unchecked") final ObjectProvider<OssMediaStorage> storage=mock(ObjectProvider.class);
 @SuppressWarnings("unchecked") final ObjectProvider<OfflineClipSources> provider=mock(ObjectProvider.class);
 final OfflineClipSources service=mock(OfflineClipSources.class);
 final OfflinePackageCodec codec=new OfflinePackageCodec(json,settings,storage,provider);
 final OfflinePackageProtocol.Selection selection=new OfflinePackageProtocol.Selection(7,false,List.of(11L));
 final String fingerprint="a".repeat(64);
 final OfflineClipSources.Binding binding=new OfflineClipSources.Binding(new OfflineClipSources.Segment(11,3,400,1400,1),new StoredMediaRecord(3,1,MediaKind.VIDEO,"private-bucket","users/1/fragments/3/video/"+"b".repeat(64),100,"b".repeat(64),"video/mp4"));
 OfflinePackageCodec.Bundle build(){
  var knowledge=json.createObjectNode().put("version",ExportProtocol.VERSION);knowledge.putArray("selectionIds").add(7);knowledge.putArray("videos").addObject().putArray("frames");knowledge.set("offlineClipSources",json.valueToTree(OfflineClipSources.publicSources(List.of(binding))));
  var doc=json.createObjectNode().put("version",OfflinePackageProtocol.CLIP_VERSION).put("sourceFingerprint",fingerprint);doc.set("knowledge",knowledge);doc.putArray("reviewStates");
  var source=new ExportContent.Capture(knowledge,List.of(),fingerprint,1,1,0,0,200);
  byte[] mp4=new byte[40];mp4[4]='f';mp4[5]='t';mp4[6]='y';mp4[7]='p';var clip=new ClipClient.Clip(400,1400,1000,ExportContent.digest(mp4),mp4);
  when(provider.getIfAvailable()).thenReturn(service);when(service.render(eq(1L),eq(selection),eq(binding),any())).thenReturn(clip);
  return codec.build(1,2,selection,new OfflinePackageContent.Snapshot(source,doc,List.of(binding)),Instant.EPOCH,()->true);
 }
 OfflinePackageCodec.Bundle mutate(OfflinePackageCodec.Bundle b,java.util.function.Consumer<ObjectNode> change)throws Exception{
  var assets=new ArrayList<>(b.assets());var d=assets.stream().filter(a->a.kind().equals("DOCUMENT")).findFirst().orElseThrow();var doc=(ObjectNode)json.readTree(d.body());change.accept(doc);byte[] bytes=ExportContent.bytes(doc,json);var replacement=new OfflinePackageMapper.Asset(ExportContent.digest(bytes),"DOCUMENT","application/json",bytes.length,bytes);assets.remove(d);assets.add(replacement);var root=(ObjectNode)json.readTree(b.manifest());root.put("documentSha256",replacement.sha256()).put("totalBytes",assets.stream().mapToLong(OfflinePackageMapper.Asset::sizeBytes).sum());root.set("resources",json.valueToTree(assets.stream().map(OfflinePackageCodec::descriptor).toList()));return new OfflinePackageCodec.Bundle(ExportContent.bytes(root,json),assets);
 }
 void invalid(OfflinePackageCodec.Bundle b){assertThatThrownBy(()->codec.validate(2,selection,fingerprint,b)).isInstanceOf(RuntimeException.class);}
 @Test void contentAddressedClipAndRelativeSourceTimeMappingArePresent()throws Exception{var b=build();assertThat(codec.validate(2,selection,fingerprint,b)).hasSize(2);var root=json.readTree(b.manifest());assertThat(root.path("version").asText()).isEqualTo(OfflinePackageProtocol.CLIP_VERSION);assertThat(root.path("includesVideoClips").booleanValue()).isTrue();var doc=json.readTree(b.assets().stream().filter(a->a.kind().equals("DOCUMENT")).findFirst().orElseThrow().body());var ref=doc.path("videoClips").get(0);assertThat(ref.path("sourceStartMs").longValue()).isEqualTo(400);assertThat(ref.path("durationMs").longValue()).isEqualTo(1000);assertThat(doc.toString()).doesNotContain("private-bucket","objectKey");verifyNoInteractions(storage);}
 @Test void alteredRangeCannotPassWithRehashedDocument()throws Exception{var b=build();invalid(mutate(b,d->((ObjectNode)d.path("videoClips").get(0)).put("sourceStartMs",401)));}
 @Test void pathTraversalOrOrphanReferenceCannotPass()throws Exception{var b=build();invalid(mutate(b,d->((ObjectNode)d.path("videoClips").get(0)).put("assetPath","../private")));invalid(mutate(b,d->((ArrayNode)d.path("videoClips")).removeAll()));}
 @Test void unselectedSegmentAndWrongCodecCannotPass()throws Exception{var b=build();invalid(mutate(b,d->((ObjectNode)d.path("videoClips").get(0)).put("segmentId",12)));invalid(mutate(b,d->((ObjectNode)d.path("videoClips").get(0)).put("codecVersion","invented")));}
 @Test void clipBytesAreHashChecked(){var b=build();var assets=new ArrayList<>(b.assets());var a=assets.stream().filter(x->x.kind().equals("VIDEO_CLIP")).findFirst().orElseThrow();var bytes=a.body().clone();bytes[15]^=1;assets.remove(a);assets.add(new OfflinePackageMapper.Asset(a.sha256(),a.kind(),a.contentType(),a.sizeBytes(),bytes));invalid(new OfflinePackageCodec.Bundle(b.manifest(),assets));}
}
