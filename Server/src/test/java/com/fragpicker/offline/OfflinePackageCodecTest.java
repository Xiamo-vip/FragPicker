package com.fragpicker.offline;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.fragpicker.export.*;
import com.fragpicker.common.api.ApiException;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.fragpicker.offline.OfflinePackageProtocol.*;

class OfflinePackageCodecTest {
    final ObjectMapper json=new ObjectMapper();
    final OfflinePackageSettings settings=new OfflinePackageSettings(false,java.time.Duration.ofSeconds(5),java.time.Duration.ofMinutes(5),java.time.Duration.ofDays(7),200,2048,16777216,67108864,5);
    @SuppressWarnings("unchecked") final ObjectProvider<com.fragpicker.integration.oss.OssMediaStorage> storage=mock(ObjectProvider.class);
    final OfflinePackageCodec codec=new OfflinePackageCodec(json,settings,storage);
    final Selection selection=new Selection(7,false);
    final String fingerprint="a".repeat(64);
    OfflinePackageContent.Snapshot snapshot(){
        var knowledge=json.createObjectNode().put("version",ExportProtocol.VERSION);
        knowledge.putArray("selectionIds").add(7);knowledge.putArray("videos").addObject().putArray("frames");
        var document=json.createObjectNode().put("version",VERSION).put("sourceFingerprint",fingerprint);
        document.set("knowledge",knowledge);document.putArray("reviewStates");
        var source=new ExportContent.Capture(knowledge,List.of(),fingerprint,1,0,0,0,200);
        return new OfflinePackageContent.Snapshot(source,document);
    }
    OfflinePackageCodec.Bundle bundle(){return codec.build(1,2,selection,snapshot(),Instant.EPOCH,()->true);}
    OfflinePackageCodec.Bundle manifest(OfflinePackageCodec.Bundle b,ObjectNode root){return new OfflinePackageCodec.Bundle(ExportContent.bytes(root,json),b.assets());}
    ObjectNode root(OfflinePackageCodec.Bundle b)throws Exception{return (ObjectNode)json.readTree(b.manifest());}
    void invalid(OfflinePackageCodec.Bundle b){assertThatThrownBy(()->codec.validate(2,selection,fingerprint,b)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("OFFLINE_ARTIFACT_INVALID"));}
    @Test void roundTripHasOneContentAddressedDocumentWithoutStorageOrModels()throws Exception{var b=bundle();assertThat(codec.validate(2,selection,fingerprint,b)).hasSize(1);assertThat(json.readTree(b.assets().getFirst().body()).path("version").asText()).isEqualTo(VERSION);verifyNoInteractions(storage);}
    @Test void rejectsIdentityVersionBooleanAndIntegralCoercion()throws Exception{var b=bundle();for(String field:List.of("packageId","topicId","totalBytes","includesImages","includesVideoClips")){var r=root(b);r.put(field,r.path(field).asText());invalid(manifest(b,r));}var r=root(b);r.put("version","UNKNOWN");invalid(manifest(b,r));r=root(b);r.put("inputFingerprint","b".repeat(64));invalid(manifest(b,r));r=root(b);r.put("unexpected",true);invalid(manifest(b,r));}
    @Test void rejectsDescriptorOverflowDuplicatesAndUnknownProperties()throws Exception{var b=bundle();var r=root(b);((ObjectNode)r.path("resources").get(0)).put("sizeBytes",4294967296L+b.assets().getFirst().sizeBytes());invalid(manifest(b,r));r=root(b);((ArrayNode)r.path("resources")).add(r.path("resources").get(0).deepCopy());invalid(manifest(b,r));r=root(b);((ObjectNode)r.path("resources").get(0)).put("path","../../other");invalid(manifest(b,r));}
    @Test void rejectsResourceCorruptionAndMissingBodies(){var b=bundle();var a=b.assets().getFirst();byte[] bytes=a.body().clone();bytes[0]^=1;invalid(new OfflinePackageCodec.Bundle(b.manifest(),List.of(new OfflinePackageMapper.Asset(a.sha256(),a.kind(),a.contentType(),a.sizeBytes(),bytes))));invalid(new OfflinePackageCodec.Bundle(b.manifest(),List.of()));invalid(new OfflinePackageCodec.Bundle(null,b.assets()));}
    @Test void rejectsMismatchedDocumentReferencesEvenWithValidNewHash()throws Exception{var b=bundle();var doc=(ObjectNode)json.readTree(b.assets().getFirst().body());((ArrayNode)doc.path("knowledge").path("selectionIds")).set(0,json.getNodeFactory().numberNode(8));byte[] bytes=ExportContent.bytes(doc,json);var a=new OfflinePackageMapper.Asset(ExportContent.digest(bytes),"DOCUMENT","application/json",bytes.length,bytes);var r=root(b);r.put("documentSha256",a.sha256()).put("totalBytes",bytes.length);r.set("resources",json.valueToTree(List.of(OfflinePackageCodec.descriptor(a))));invalid(new OfflinePackageCodec.Bundle(ExportContent.bytes(r,json),List.of(a)));}
    @Test void interruptedWorkerCannotFinishBundle(){assertThatThrownBy(()->codec.build(1,2,selection,snapshot(),Instant.EPOCH,()->false)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("OFFLINE_INTERRUPTED"));verifyNoInteractions(storage);}
    @Test void oversizeDocumentFailsBeforePublication(){var s=snapshot();s.document().put("extra","x".repeat(settings.maxAssetBytes()));assertThatThrownBy(()->codec.build(1,2,selection,s,Instant.EPOCH,()->true)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("OFFLINE_TOO_LARGE"));}
    @Test void manifestRequiresOneSupportedDocument()throws Exception{var b=bundle();var r=root(b);r.put("documentSha256","0".repeat(64));invalid(manifest(b,r));var a=b.assets().getFirst();invalid(new OfflinePackageCodec.Bundle(b.manifest(),List.of(new OfflinePackageMapper.Asset(a.sha256(),"EXECUTABLE","application/octet-stream",a.sizeBytes(),a.body()))));}
}
