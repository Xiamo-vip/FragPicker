package com.fragpicker.export;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.export.ExportProtocol.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ExportProtocolTest {
 private final ObjectMapper json=new ObjectMapper();
 private String selection="{\"scope\":\"VIDEO\",\"ids\":[2,1],\"includeImages\":false}";
 @Test void selectionSortsIdsAndBindsExplicitImageChoice()throws Exception{var s=json.readValue(selection,Selection.class);assertThat(s.ids()).containsExactly(1L,2L);assertThat(s.includeImages()).isFalse();assertThat(s.toString()).doesNotContain("1","2");}
 @Test void scopesRejectMissingForeignShapeNegativeDuplicateAndUnboundedIds(){for(String s:List.of(selection.replace("[2,1]","[]"),selection.replace("VIDEO","LIBRARY"),selection.replace("VIDEO","TOPIC"),selection.replace("[2,1]","[1,1]"),selection.replace("[2,1]","[-1]"),selection.replace("[2,1]","[\"1\"]"),selection.replace("[2,1]","[1.5]"),selection.replace("false","\"false\""),selection.replace("false","null"),selection.replace("VIDEO","HOST"),selection.replace("}",",\"owner\":1}"),selection.replace("\"scope\":\"VIDEO\"","\"scope\":\"VIDEO\",\"scope\":\"LIBRARY\""))){assertThatThrownBy(()->json.readValue(s,Selection.class)).isInstanceOf(Exception.class);}assertThatThrownBy(()->new Selection("VIDEO",java.util.stream.LongStream.range(1,202).boxed().toList(),false)).isInstanceOf(RuntimeException.class);}
 @Test void exactConfirmationDisallowsExtrasCoercionNullAndUnsupportedFormats()throws Exception{var r=new Request(UUID.randomUUID().toString(),json.readValue(selection,Selection.class),"JSON","a".repeat(64),true);String raw=json.writeValueAsString(r);assertThat(json.readValue(raw,Request.class)).isEqualTo(r);for(String s:List.of(raw.replace("true","false"),raw.replace("\"confirmed\":true","\"confirmed\":\"true\""),raw.replace("\"format\":\"JSON\"","\"format\":\"PDF\""),raw.replace("\"confirmed\":true","\"confirmed\":true,\"confirmed\":true"),raw.replaceFirst("\\{","{\"userId\":5,"),raw.replace("a".repeat(64),"x"))){assertThatThrownBy(()->json.readValue(s,Request.class)).isInstanceOf(Exception.class);}assertThatThrownBy(()->json.readValue(raw.replace("\"scope\":\"VIDEO\"","\"scope\":\"VIDEO\",\"scope\":\"LIBRARY\""),Request.class)).isInstanceOf(Exception.class);}
 @Test void cancelRequiresRealIntegerAndTrue(){for(String s:List.of("{\"expectedRevision\":\"1\",\"confirmed\":true}","{\"expectedRevision\":1.2,\"confirmed\":true}","{\"expectedRevision\":0,\"confirmed\":true}","{\"expectedRevision\":1,\"confirmed\":false}","{\"expectedRevision\":1,\"confirmed\":true,\"userId\":1}"))assertThatThrownBy(()->json.readValue(s,Cancel.class)).isInstanceOf(Exception.class);}
 @Test void canonicalBytesIgnoreObjectKeyOrderButPreserveArraysAndUnicode()throws Exception{var a=json.readTree("{\"中文\":[1,2],\"a\":{\"z\":1,\"x\":2}}");var b=json.readTree("{\"a\":{\"x\":2,\"z\":1},\"中文\":[1,2]}");assertThat(ExportContent.bytes(a,json)).isEqualTo(ExportContent.bytes(b,json));assertThat(ExportContent.digest(ExportContent.bytes(a,json))).matches("[a-f0-9]{64}");}
 @Test void settingsRejectUnboundedMemoryTimingAndRows(){assertThatThrownBy(()->new ExportSettings(true,Duration.ZERO,Duration.ofMinutes(5),Duration.ofDays(1),100,100,1024,1024)).isInstanceOf(IllegalArgumentException.class);assertThatThrownBy(()->new ExportSettings(true,Duration.ofSeconds(1),Duration.ofSeconds(1),Duration.ofDays(1),100,100,1024,1024)).isInstanceOf(IllegalArgumentException.class);assertThatThrownBy(()->new ExportSettings(true,Duration.ofSeconds(1),Duration.ofMinutes(1),Duration.ofDays(8),100,100,1024,1024)).isInstanceOf(IllegalArgumentException.class);}
}
