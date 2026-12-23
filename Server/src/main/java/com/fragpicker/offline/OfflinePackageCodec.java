package com.fragpicker.offline;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.export.*;
import com.fragpicker.integration.oss.OssMediaStorage;
import java.time.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import static com.fragpicker.offline.OfflinePackageProtocol.*;

@Service @Profile("database")
public class OfflinePackageCodec {
    public record Descriptor(String sha256,String kind,String contentType,int sizeBytes){}
    public record Bundle(byte[] manifest,List<OfflinePackageMapper.Asset> assets){@Override public String toString(){return "OfflineBundle[REDACTED]";}}
    private final ObjectMapper json;private final OfflinePackageSettings settings;private final ObjectProvider<OssMediaStorage> storage;
    public OfflinePackageCodec(ObjectMapper json,OfflinePackageSettings settings,ObjectProvider<OssMediaStorage> storage){this.json=json;this.settings=settings;this.storage=storage;}
    public Bundle build(long owner,long id,OfflinePackageProtocol.Selection selection,OfflinePackageContent.Snapshot snapshot,Instant now,BooleanSupplier alive){
        var assets=new TreeMap<String,OfflinePackageMapper.Asset>();byte[] document=ExportContent.bytes(snapshot.document(),json);add(assets,"DOCUMENT","application/json",document);long total=document.length;
        if(selection.includeImages())for(var frame:snapshot.source().frames()){
            if(!alive.getAsBoolean())throw error(HttpStatus.CONFLICT,"OFFLINE_INTERRUPTED");if(!Objects.equals(frame.objectKey(),"users/"+owner+"/fragments/"+frame.fragmentId()+"/frame/"+frame.sha256()))throw invalidArtifact();if(assets.containsKey(frame.sha256()))continue;
            var oss=storage.getIfAvailable();if(oss==null)throw error(HttpStatus.SERVICE_UNAVAILABLE,"OFFLINE_MEDIA_UNAVAILABLE");byte[] bytes=oss.exportFrame(owner,frame.fragmentId(),frame.bucket(),frame.objectKey(),frame.sizeBytes(),frame.sha256());add(assets,"FRAME","image/jpeg",bytes);total+=bytes.length;if(total>settings.maxPackageBytes())throw OfflinePackageContent.large();
        }
        if(!alive.getAsBoolean())throw error(HttpStatus.CONFLICT,"OFFLINE_INTERRUPTED");var root=json.createObjectNode().put("version",VERSION).put("packageId",id).put("topicId",selection.topicId()).put("inputFingerprint",snapshot.source().fingerprint()).put("generatedAt",now.toString()).put("documentSha256",ExportContent.digest(document)).put("totalBytes",total).put("reviewSyncVersion",com.fragpicker.sync.OfflineReviewProtocol.VERSION).put("includesImages",selection.includeImages()).put("includesVideoClips",false);root.set("resources",json.valueToTree(assets.values().stream().map(OfflinePackageCodec::descriptor).toList()));byte[] manifest=ExportContent.bytes(root,json);var bundle=new Bundle(manifest,List.copyOf(assets.values()));validate(id,selection,snapshot.source().fingerprint(),bundle);return bundle;
    }
    private void add(Map<String,OfflinePackageMapper.Asset> values,String kind,String mime,byte[] bytes){if(bytes.length<1 || bytes.length>settings.maxAssetBytes() || values.size()>=settings.maxResources())throw OfflinePackageContent.large();String hash=ExportContent.digest(bytes);var a=new OfflinePackageMapper.Asset(hash,kind,mime,bytes.length,bytes);var old=values.putIfAbsent(hash,a);if(old!=null && (!old.kind().equals(kind) || !Arrays.equals(old.body(),bytes)))throw invalidArtifact();}
    public List<Descriptor> validate(long id,Selection selection,String fingerprint,Bundle bundle){
        try{
            if(bundle==null || bundle.manifest()==null || bundle.manifest().length<1 || bundle.manifest().length>512*1024 || bundle.assets()==null || bundle.assets().isEmpty() || bundle.assets().size()>settings.maxResources())throw invalidArtifact();
            var root=json.readTree(bundle.manifest());if(!fields(root,Set.of("version","packageId","topicId","inputFingerprint","generatedAt","documentSha256","totalBytes","reviewSyncVersion","includesImages","includesVideoClips","resources")) || !strings(root,"version","inputFingerprint","generatedAt","documentSha256","reviewSyncVersion") || !exact(root,"packageId") || !exact(root,"topicId") || !exact(root,"totalBytes") || !root.path("includesImages").isBoolean() || !root.path("includesVideoClips").isBoolean() || !com.fragpicker.sync.OfflineReviewProtocol.VERSION.equals(root.path("reviewSyncVersion").asText()) || !VERSION.equals(root.path("version").asText()) || root.path("packageId").longValue()!=id || root.path("topicId").longValue()!=selection.topicId() || !root.path("inputFingerprint").asText().equals(fingerprint) || root.path("includesImages").asBoolean()!=selection.includeImages() || root.path("includesVideoClips").asBoolean(true))throw invalidArtifact();
            Instant.parse(root.path("generatedAt").asText());var resources=root.path("resources");if(!resources.isArray() || resources.size()!=bundle.assets().size())throw invalidArtifact();var found=new TreeMap<String,OfflinePackageMapper.Asset>();long size=0;int docs=0;JsonNode documentNode=null;
            for(var a:bundle.assets()){
                if(a==null || !hash(a.sha256()) || a.body()==null || a.sizeBytes()!=a.body().length || a.sizeBytes()<1 || a.sizeBytes()>settings.maxAssetBytes() || !ExportContent.digest(a.body()).equals(a.sha256()) || found.putIfAbsent(a.sha256(),a)!=null)throw invalidArtifact();size+=a.sizeBytes();
                if(a.kind().equals("DOCUMENT") && a.contentType().equals("application/json")){docs++;if(!a.sha256().equals(root.path("documentSha256").asText()))throw invalidArtifact();var doc=json.readTree(a.body());documentNode=doc;if(!VERSION.equals(doc.path("version").asText()) || !fingerprint.equals(doc.path("sourceFingerprint").asText()))throw invalidArtifact();}
                else if(!selection.includeImages() || !a.kind().equals("FRAME") || !a.contentType().equals("image/jpeg") || a.sizeBytes()>3*1024*1024 || a.sizeBytes()<4 || a.body()[0]!=(byte)0xff || a.body()[1]!=(byte)0xd8 || a.body()[a.sizeBytes()-2]!=(byte)0xff || a.body()[a.sizeBytes()-1]!=(byte)0xd9)throw invalidArtifact();
            }
            if(docs!=1 || size!=root.path("totalBytes").longValue() || size>settings.maxPackageBytes() || documentNode==null)throw invalidArtifact();
            var knowledge=documentNode.path("knowledge");if(!ExportProtocol.VERSION.equals(knowledge.path("version").asText()) || !knowledge.path("videos").isArray() || !knowledge.path("selectionIds").isArray() || knowledge.path("selectionIds").size()!=1 || knowledge.path("selectionIds").get(0).longValue()!=selection.topicId() || !documentNode.path("reviewStates").isArray())throw invalidArtifact();
            var referenced=new HashSet<String>();for(var video:knowledge.path("videos"))for(var frame:video.path("frames")){if(selection.includeImages()){String sha=frame.path("sha256").asText();var image=found.get(sha);if(image==null || !image.kind().equals("FRAME") || frame.path("sizeBytes").longValue()!=image.sizeBytes() || !frame.path("assetPath").asText().equals("resources/"+sha) || !frame.path("imageAvailability").asText().equals("BUNDLED"))throw invalidArtifact();referenced.add(sha);}else if(frame.hasNonNull("assetPath"))throw invalidArtifact();}
            if(!referenced.equals(found.values().stream().filter(a->a.kind().equals("FRAME")).map(OfflinePackageMapper.Asset::sha256).collect(java.util.stream.Collectors.toSet())))throw invalidArtifact();var rows=new ArrayList<Descriptor>();var seen=new HashSet<String>();for(var node:resources){if(!fields(node,Set.of("sha256","kind","contentType","sizeBytes")) || !strings(node,"sha256","kind","contentType") || !exact(node,"sizeBytes"))throw invalidArtifact();var a=found.get(node.path("sha256").asText());if(a==null || !seen.add(a.sha256()) || !node.path("kind").asText().equals(a.kind()) || !node.path("contentType").asText().equals(a.contentType()) || node.path("sizeBytes").longValue()!=a.sizeBytes())throw invalidArtifact();rows.add(descriptor(a));}return List.copyOf(rows);
        }catch(com.fragpicker.common.api.ApiException e){throw e;}catch(Exception e){throw invalidArtifact();}
    }
    private static boolean fields(JsonNode n,Set<String> expected){if(!n.isObject())return false;var keys=new HashSet<String>();n.fieldNames().forEachRemaining(keys::add);return keys.equals(expected);}
    private static boolean strings(JsonNode n,String...keys){return Arrays.stream(keys).allMatch(k->n.path(k).isTextual());}
    private static boolean exact(JsonNode n,String key){return n.path(key).isIntegralNumber() && n.path(key).canConvertToLong();}
    public List<Descriptor> descriptors(byte[] bytes){try{var root=json.readTree(bytes);var a=root.path("resources");if(!a.isArray() || a.size()<1 || a.size()>settings.maxResources())throw invalidArtifact();var out=new ArrayList<Descriptor>();for(var v:a)out.add(new Descriptor(v.path("sha256").asText(),v.path("kind").asText(),v.path("contentType").asText(),v.path("sizeBytes").intValue()));return List.copyOf(out);}catch(Exception e){throw invalidArtifact();}}
    static Descriptor descriptor(OfflinePackageMapper.Asset a){return new Descriptor(a.sha256(),a.kind(),a.contentType(),a.sizeBytes());}
    public static com.fragpicker.common.api.ApiException invalidArtifact(){return error(HttpStatus.GONE,"OFFLINE_ARTIFACT_INVALID");}
}
