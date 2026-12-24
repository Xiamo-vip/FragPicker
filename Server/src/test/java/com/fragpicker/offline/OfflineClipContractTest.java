package com.fragpicker.offline;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class OfflineClipContractTest {
 @Test void explicitClipSelectionIsVersionedAndAccepted() throws Exception {
  var request=new ObjectMapper().readValue("{\"version\":\"OFFLINE_TOPIC_CLIPS_V2\",\"requestKey\":\"00000000-0000-0000-0000-000000000001\",\"selection\":{\"topicId\":7,\"includeImages\":false,\"clipSegmentIds\":[11]},\"expectedFingerprint\":\""+"a".repeat(64)+"\",\"confirmed\":true}",OfflinePackageProtocol.Request.class);
  assertThat(request.version()).isEqualTo("OFFLINE_TOPIC_CLIPS_V2");
 }
 @Test void legacySelectionSerializesWithoutNewField()throws Exception{
  var json=new ObjectMapper();assertThat(json.readTree(json.writeValueAsBytes(new OfflinePackageProtocol.Selection(7,false))).size()).isEqualTo(2);
 }
 @Test void rejectsEmptyDuplicateCoercedOversizeAndUnconfirmedClipRequests(){
  var json=new ObjectMapper();String base="{\"topicId\":7,\"includeImages\":false,\"clipSegmentIds\":";
  for(String value:java.util.List.of("[]","[1,1]","[0]","[-1]","[true]","[1.0]","[\"1\"]","null","[1,2,3,4,5,6,7,8,9]"))assertThatThrownBy(()->json.readValue(base+value+"}",OfflinePackageProtocol.Selection.class)).isInstanceOf(Exception.class);
  assertThatThrownBy(()->json.readValue("{\"topicId\":7,\"includeImages\":false,\"clipSegmentIds\":[1],\"clipSegmentIds\":[2]}",OfflinePackageProtocol.Selection.class)).isInstanceOf(Exception.class);
  var chosen=new OfflinePackageProtocol.Selection(7,false,java.util.List.of(11L));
  assertThatThrownBy(()->new OfflinePackageProtocol.Request(OfflinePackageProtocol.VERSION,"00000000-0000-0000-0000-000000000001",chosen,"a".repeat(64),true)).isInstanceOf(Exception.class);
  assertThatThrownBy(()->new OfflinePackageProtocol.Request(OfflinePackageProtocol.CLIP_VERSION,"00000000-0000-0000-0000-000000000001",new OfflinePackageProtocol.Selection(7,false),"a".repeat(64),true)).isInstanceOf(Exception.class);
 }
}
