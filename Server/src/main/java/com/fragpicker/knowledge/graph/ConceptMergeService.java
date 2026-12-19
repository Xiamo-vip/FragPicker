package com.fragpicker.knowledge.graph;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.user.UserAccountMapper;
import java.util.Objects;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
@Transactional(isolation=Isolation.READ_COMMITTED,timeout=15)
public class ConceptMergeService {
    public record Merge(long targetId,String expectedSourceName,String expectedTargetName) {}
    private final UserAccountMapper users;
    private final ConceptEditMapper nodes;
    private final ConceptMergeMapper data;
    private final RelationPreferenceMapper choices;
    public ConceptMergeService(UserAccountMapper users,ConceptEditMapper nodes,ConceptMergeMapper data,RelationPreferenceMapper choices) {
        this.choices=choices;
        this.users=users;this.nodes=nodes;this.data=data;
    }
    private static ApiException fail(HttpStatus status,String code) {
        return new ApiException(status,code,"请刷新知识节点后确认合并目标");
    }
    private void preferences(long owner,long source,long target) {
        var rows=data.preferences(owner,source);
        if(rows.size()>1000) throw fail(HttpStatus.CONFLICT,"CONCEPT_MERGE_TOO_LARGE");
        for(var row:rows) {
            long a=row.sourceId()==source ? target : row.sourceId();
            long b=row.targetId()==source ? target : row.targetId();
            if(a==b) continue;
            boolean symmetric=java.util.Set.of("RELATED_TO","CONTRASTS").contains(row.kind());
            boolean swapped=symmetric && a>b;
            if(swapped) {long temp=a;a=b;b=temp;}
            String correction=row.correctedKind();
            boolean directed=correction!=null && !java.util.Set.of("RELATED_TO","CONTRASTS").contains(correction);
            boolean reverse=directed && (row.reversed() ^ swapped);
            var previous=choices.get(owner,a,b,row.kind());
            if(previous!=null && (previous.hidden()!=row.hidden()
                    || !Objects.equals(previous.correctedKind(),correction) || previous.reversed()!=reverse))
                throw fail(HttpStatus.CONFLICT,"RELATION_MERGE_CONFLICT");
            long revision=Math.addExact(Math.max(row.revision(),previous==null ? 0 : previous.revision()),1);
            choices.save(owner,a,b,row.kind(),
                    new RelationPreferenceMapper.Preference(row.hidden(),correction,reverse,revision));
        }
    }
    public ConceptEditMapper.Node merge(long owner,long source,Merge request) {
        if(request==null || source<=0 || request.targetId()<=0 || source==request.targetId())
            throw fail(HttpStatus.BAD_REQUEST,"INVALID_CONCEPT_MERGE");
        var user=users.lockById(owner);
        if(user==null || !Boolean.TRUE.equals(user.getEnabled())) throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");
        var from=nodes.get(owner,source);
        var to=nodes.get(owner,request.targetId());
        if(from==null || to==null) throw fail(HttpStatus.NOT_FOUND,"CONCEPT_NOT_FOUND");
        if(!Objects.equals(from.name(),request.expectedSourceName()) || !Objects.equals(to.name(),request.expectedTargetName()))
            throw fail(HttpStatus.CONFLICT,"CONCEPT_CHANGED");
        preferences(owner,source,to.id());
        data.links(owner,source,to.id());
        data.relations(owner,source,to.id());
        data.aliases(owner,source,to.id());
        if(data.remove(owner,source)!=1) throw new IllegalStateException("Missing merge source");
        return to;
    }
}
