package com.fragpicker.knowledge.graph;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.user.UserAccountMapper;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
@Transactional(isolation=Isolation.READ_COMMITTED,timeout=10)
public class ConceptEditService {
    private final UserAccountMapper users;
    private final ConceptEditMapper data;
    public ConceptEditService(UserAccountMapper users,ConceptEditMapper data) { this.users=users;this.data=data; }
    public record Edit(String expectedName,String name,String kind) {}
    public record Alias(String name) {}
    private static ApiException fail(HttpStatus status,String code) { return new ApiException(status,code,"请刷新知识节点并检查名称是否重复"); }
    private static String name(String value) {
        if(value==null || value.codePoints().anyMatch(Character::isISOControl)) throw fail(HttpStatus.BAD_REQUEST,"INVALID_CONCEPT");
        String normalized=ConceptProjection.normalize(value);
        if(normalized.isBlank() || normalized.codePointCount(0,normalized.length())>128) throw fail(HttpStatus.BAD_REQUEST,"INVALID_CONCEPT");
        return normalized;
    }
    private ConceptEditMapper.Node lock(long owner,long id) {
        var user=owner>0 ? users.lockById(owner) : null;
        if(user==null || !Boolean.TRUE.equals(user.getEnabled())) throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");
        var node=id>0 ? data.get(owner,id) : null;
        if(node==null) throw fail(HttpStatus.NOT_FOUND,"CONCEPT_NOT_FOUND");
        return node;
    }
    private void alias(long owner,long id,String text) {
        String key=text.toLowerCase(Locale.ROOT);
        Long existing=data.resolve(owner,key);
        if(existing!=null && existing!=id) throw fail(HttpStatus.CONFLICT,"CONCEPT_NAME_TAKEN");
        if(existing==null) data.alias(owner,id,key);
    }
    public ConceptEditMapper.Node edit(long owner,long id,Edit edit) {
        if(edit==null || edit.kind()==null || !Set.of("CONCEPT","TERM","PERSON","WORK","EXAMPLE","METHOD","STEP").contains(edit.kind()))
            throw fail(HttpStatus.BAD_REQUEST,"INVALID_CONCEPT");
        String next=name(edit.name());
        var current=lock(owner,id);
        if(current.name().equals(next) && current.kind().equals(edit.kind())) return current;
        if(!Objects.equals(current.name(),edit.expectedName())) throw fail(HttpStatus.CONFLICT,"CONCEPT_CHANGED");
        alias(owner,id,next);
        // Keep the original label searchable, even if it was not the canonical alias.
        alias(owner,id,name(current.name()));
        if(data.update(owner,id,next,edit.kind())!=1) throw new IllegalStateException("Missing owned concept");
        return data.get(owner,id);
    }
    public ConceptEditMapper.Node addAlias(long owner,long id,Alias input) {
        if(input==null) throw fail(HttpStatus.BAD_REQUEST,"INVALID_CONCEPT");
        String text=name(input.name());
        var current=lock(owner,id);
        alias(owner,id,text);
        return current;
    }
}
