package com.fragpicker.knowledge.graph;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.user.UserAccountMapper;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
public class RelationPreferenceService {
    public record Edit(long expectedRevision,boolean hidden,String correctedKind,boolean reversed) {}
    private static final Set<String> KINDS=Set.of("RELATED_TO","PREREQUISITE","SUPPORTS","CONTRASTS","EXAMPLE_OF","PART_OF");
    private final RelationPreferenceMapper data;
    private final ConceptEditMapper nodes;
    private final UserAccountMapper users;
    public RelationPreferenceService(RelationPreferenceMapper data,ConceptEditMapper nodes,UserAccountMapper users) {
        this.data=data;this.nodes=nodes;this.users=users;
    }
    private static ApiException fail(HttpStatus status,String code) {return new ApiException(status,code,"请刷新关系并核对修改内容");}
    private void validate(long source,long target,String kind) {
        if(source<=0 || target<=0 || source==target || kind==null || !KINDS.contains(kind)
                || (Set.of("RELATED_TO","CONTRASTS").contains(kind) && source>target))
            throw fail(HttpStatus.BAD_REQUEST,"INVALID_RELATION");
    }
    private RelationPreferenceMapper.Preference current(long owner,long source,long target,String kind) {
        if(nodes.get(owner,source)==null || nodes.get(owner,target)==null)
            throw fail(HttpStatus.NOT_FOUND,"RELATION_NOT_FOUND");
        var existing=data.get(owner,source,target,kind);
        if(existing==null && data.evidence(owner,source,target,kind)==0) throw fail(HttpStatus.NOT_FOUND,"RELATION_NOT_FOUND");
        return existing==null ? new RelationPreferenceMapper.Preference(false,null,false,0) : existing;
    }
    public record Cursor(long source,long target,String kind) {}
    public record HiddenPage(java.util.List<RelationPreferenceMapper.Hidden> items,Cursor next) {}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=5)
    public HiddenPage hidden(long owner,long focus,long afterSource,long afterTarget,String afterKind,int limit) {
        if(focus<=0 || limit<1 || limit>50 || afterKind==null || afterSource<0 || afterTarget<0)
            throw fail(HttpStatus.BAD_REQUEST,"INVALID_RELATION");
        if(afterSource==0) {
            if(afterTarget!=0 || !afterKind.isEmpty()) throw fail(HttpStatus.BAD_REQUEST,"INVALID_RELATION");
        } else validate(afterSource,afterTarget,afterKind);
        if(nodes.get(owner,focus)==null) throw fail(HttpStatus.NOT_FOUND,"CONCEPT_NOT_FOUND");
        var rows=data.hidden(owner,focus,afterSource,afterTarget,afterKind,limit+1);
        var items=rows.stream().limit(limit).toList();
        var last=items.isEmpty() ? null : items.getLast();
        return new HiddenPage(items,rows.size()>limit ? new Cursor(last.originalSourceId(),last.originalTargetId(),last.originalKind()) : null);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public RelationPreferenceMapper.Preference get(long owner,long source,long target,String kind) {
        validate(source,target,kind);return current(owner,source,target,kind);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED,timeout=10)
    public RelationPreferenceMapper.Preference edit(long owner,long source,long target,String kind,Edit edit) {
        validate(source,target,kind);
        if(edit==null || edit.expectedRevision()<0 || (edit.correctedKind()!=null && !KINDS.contains(edit.correctedKind()))
                || (edit.correctedKind()==null && edit.reversed()))
            throw fail(HttpStatus.BAD_REQUEST,"INVALID_RELATION");
        var user=users.lockById(owner);
        if(user==null || !Boolean.TRUE.equals(user.getEnabled())) throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");
        var old=current(owner,source,target,kind);
        if(old.revision()!=edit.expectedRevision()) throw fail(HttpStatus.CONFLICT,"RELATION_CHANGED");
        var next=new RelationPreferenceMapper.Preference(edit.hidden(),edit.correctedKind(),edit.reversed(),Math.addExact(old.revision(),1));
        data.save(owner,source,target,kind,next);return next;
    }
}
