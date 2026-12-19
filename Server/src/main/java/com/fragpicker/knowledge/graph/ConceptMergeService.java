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
    public ConceptMergeService(UserAccountMapper users,ConceptEditMapper nodes,ConceptMergeMapper data) {
        this.users=users;this.nodes=nodes;this.data=data;
    }
    private static ApiException fail(HttpStatus status,String code) {
        return new ApiException(status,code,"请刷新知识节点后确认合并目标");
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
        data.links(owner,source,to.id());
        data.relations(owner,source,to.id());
        data.aliases(owner,source,to.id());
        if(data.remove(owner,source)!=1) throw new IllegalStateException("Missing merge source");
        return to;
    }
}
