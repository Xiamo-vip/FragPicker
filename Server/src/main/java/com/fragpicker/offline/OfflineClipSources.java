package com.fragpicker.offline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.export.ExportContent;
import com.fragpicker.ingestion.StoredMediaMapper;
import com.fragpicker.ingestion.StoredMediaRecord;
import com.fragpicker.integration.oss.*;
import com.fragpicker.integration.visual.ClipClient;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.apache.ibatis.annotations.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import static com.fragpicker.offline.OfflinePackageProtocol.*;

/** Owner/topic checked source binding. No network work runs in this reader's caller transaction. */
@Service @Profile("database")
public class OfflineClipSources {
    public record Segment(long id,long fragmentId,long startMs,long endMs,long revision){}
    public record Binding(Segment segment,StoredMediaRecord media){@Override public String toString(){return "OfflineClipBinding[REDACTED]";}}
    public record PublicSource(long segmentId,long fragmentId,long startMs,long endMs,long segmentRevision,String sourceSha256,String codecVersion){}
    @Mapper public interface Data {
        @Select("SELECT s.id,s.fragment_id,s.start_ms,s.end_ms,s.revision FROM knowledge_segments s JOIN learning_topic_fragments x ON x.user_id=s.user_id AND x.fragment_id=s.fragment_id JOIN learning_topics t ON t.id=x.topic_id AND t.user_id=x.user_id AND t.deleted_at IS NULL WHERE s.user_id=#{owner} AND s.id=#{segment} AND x.topic_id=#{topic}")
        Segment source(@Param("owner")long owner,@Param("topic")long topic,@Param("segment")long segment);
    }
    private final Data data;private final StoredMediaMapper media;private final ObjectProvider<OssMediaStorage> storage;private final ObjectProvider<ClipClient> client;
    public OfflineClipSources(Data data,StoredMediaMapper media,ObjectProvider<OssMediaStorage> storage,ObjectProvider<ClipClient> client){this.data=data;this.media=media;this.storage=storage;this.client=client;}
    public List<Binding> capture(long owner,Selection selection){
        var out=new ArrayList<Binding>();
        for(long id:selection.clipSegmentIds()){
            var s=data.source(owner,selection.topicId(),id);if(s==null)throw missing();
            if(s.id()!=id || s.revision()<1 || s.startMs()<0 || s.endMs()>14_400_000 || s.endMs()-s.startMs()<250 || s.endMs()-s.startMs()>120_000)throw invalid();
            var m=media.find(s.fragmentId(),owner,MediaKind.VIDEO);
            if(m==null || m.userId()!=owner || m.fragmentId()!=s.fragmentId() || m.kind()!=MediaKind.VIDEO || !hash(m.sha256()) || !Objects.equals(m.objectKey(),"users/"+owner+"/fragments/"+s.fragmentId()+"/video/"+m.sha256()) || m.bucket()==null || m.bucket().isBlank() || !"video/mp4".equals(m.contentType()) || m.sizeBytes()<8 || m.sizeBytes()>512L*1024*1024)throw missing();
            out.add(new Binding(s,m));
        }
        return List.copyOf(out);
    }
    public static List<PublicSource> publicSources(List<Binding> bindings){return bindings.stream().map(b->new PublicSource(b.segment().id(),b.segment().fragmentId(),b.segment().startMs(),b.segment().endMs(),b.segment().revision(),b.media().sha256(),ClipClient.VERSION)).toList();}
    public ClipClient.Clip render(long owner,Selection selection,Binding binding,BooleanSupplier alive){
        active(alive);if(!capture(owner,selection).contains(binding))throw changed();
        var oss=storage.getIfAvailable();var clips=client.getIfAvailable();if(oss==null || clips==null)throw unavailable();
        Path directory=null;
        try{
            directory=Files.createTempDirectory("fragpicker-offline-clip-");var s=binding.segment();var m=binding.media();
            try(var input=oss.visualInput(owner,s.fragmentId(),m.bucket(),m.objectKey(),m.sizeBytes(),directory)){
                active(alive);if(!capture(owner,selection).contains(binding))throw changed();
                var result=clips.clip(input.file(),s.startMs(),s.endMs(),alive);active(alive);
                if(!capture(owner,selection).contains(binding))throw changed();return result;
            }
        }catch(java.io.IOException | OssStorageFailure | ClipClient.Failure e){throw unavailable();}
        finally{if(directory!=null)try{Files.delete(directory);}catch(java.io.IOException e){throw unavailable();}}
    }
    static void active(BooleanSupplier alive){if(!alive.getAsBoolean())throw error(HttpStatus.CONFLICT,"OFFLINE_INTERRUPTED");}
    static com.fragpicker.common.api.ApiException missing(){return error(HttpStatus.NOT_FOUND,"OFFLINE_CLIP_SOURCE_UNAVAILABLE");}
    static com.fragpicker.common.api.ApiException changed(){return error(HttpStatus.CONFLICT,"OFFLINE_SOURCE_CHANGED");}
    static com.fragpicker.common.api.ApiException unavailable(){return error(HttpStatus.SERVICE_UNAVAILABLE,"OFFLINE_MEDIA_UNAVAILABLE");}
}
