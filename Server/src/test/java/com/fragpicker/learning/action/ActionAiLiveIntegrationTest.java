package com.fragpicker.learning.action;

import com.fasterxml.jackson.databind.JsonNode;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.ingestion.*;
import com.fragpicker.knowledge.KnowledgeResultMapper;
import com.fragpicker.knowledge.segment.*;
import com.fragpicker.user.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
@EnabledIfEnvironmentVariable(named="ACTION_AI_LIVE_CONFIRMED",matches="true")
@EnabledIfEnvironmentVariable(named="AI_CHAT_API_KEY",matches=".+")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class ActionAiLiveIntegrationTest {
    private static final String SCHEMA="fragpicker_action_ai_live_"+UUID.randomUUID().toString().replace("-","");
    private static final String TEXT="间隔重复需要根据回忆表现安排下一次复习。";
    @Autowired com.fragpicker.usage.UsageLedgerService ledger;
    @Autowired ActionAiUsageGateway gateway;
    @Autowired ActionAiQueue queue;
    @Autowired ActionAiMapper jobs;
    @Autowired ActionAiPreviewService previews;
    @Autowired SegmentService segments;
    @Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;
    @Autowired UserAccountMapper users;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate http;
    final List<Long> owners=new ArrayList<>();
    @DynamicPropertySource static void database(DynamicPropertyRegistry r){
        String original=System.getenv("DB_TEST_URL"),u=System.getenv("DB_TEST_USERNAME"),p=System.getenv("DB_TEST_PASSWORD");
        try(var c=java.sql.DriverManager.getConnection(original,u,p);var s=c.createStatement()){s.execute("CREATE DATABASE "+SCHEMA+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");}catch(java.sql.SQLException e){throw new IllegalStateException(e);}
        int q=original.indexOf('?');String address=q<0?original:original.substring(0,q);
        r.add("spring.datasource.url",()->address.substring(0,address.lastIndexOf('/')+1)+SCHEMA+(q<0?"":original.substring(q)));
        r.add("spring.datasource.username",()->u);r.add("spring.datasource.password",()->p);
        r.add("fragpicker.actions.ai.enabled",()->true);r.add("fragpicker.actions.ai.poll-delay",()->"1h");
        r.add("fragpicker.integrations.chat.enabled",()->true);r.add("fragpicker.knowledge.index.enabled",()->false);

    }
    @AfterEach void cleanup(){for(long owner:owners)jdbc.update("DELETE FROM users WHERE id=?",owner);}
    @AfterAll static void drop()throws Exception{try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+SCHEMA);}}
    long owner(){var u=new UserAccount();String n="rev_"+UUID.randomUUID().toString().substring(0,12);u.setUsername(n);u.setUsernameNormalized(n);u.setPasswordHash("fixture-placeholder");users.insert(u);owners.add(u.getId());return u.getId();}
    SegmentService.Saved source(long owner,String text){
        var v=submissions.submit(owner,UUID.randomUUID().toString(),new SubmissionRequest("https://b23.tv/"+UUID.randomUUID(),null));
        knowledge.insert(v.fragmentId(),owner,5000,"原摘要","[]");
        if(text!=null)knowledge.insertSentence(v.fragmentId(),owner,0,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",1,1000,3000,text));
        jdbc.update("UPDATE fragments SET status='READY' WHERE id=?",v.fragmentId());
        return segments.save(owner,new SegmentService.Draft(v.fragmentId(),1000L,3000L,"我的知识笔记"));
    }
    void code(Runnable work,HttpStatus status,String code){assertThatThrownBy(work::run).isInstanceOfSatisfying(ApiException.class,e->{assertThat(e.status()).isEqualTo(status);assertThat(e.code()).isEqualTo(code);});}

    @Test void explicitlyConfirmedSingleRealProviderCallProducesOnlyReviewableDrafts(){
        long owner=owner();var source=source(owner,"先在新建的测试工作簿输入两列数字，再用求和函数计算总和，最后与手算结果核对。");var p=previews.preview(owner,source.id(),"提炼一个可以手动核对的练习");var quote=ledger.budget(owner).currentQuote();
        ledger.update(owner,new com.fragpicker.usage.UsageLedgerService.Change(0L,true,1,null,quote.fingerprint(),false));
        var job=queue.enqueue(owner,UUID.randomUUID().toString(),new ActionAiQueue.Confirmation(source.id(),p.goal(),p.inputFingerprint(),quote.fingerprint(),true));var lease=queue.claim().orElseThrow();var result=gateway.generate(lease,quote.fingerprint());assertThat(queue.complete(lease)).isTrue();assertThat(result.reviewRequired()).isTrue();assertThat(result.persisted()).isFalse();assertThat(result.items().size()).isBetween(0,5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_usage WHERE user_id=? AND purpose='ACTION_GENERATE'",Integer.class,owner)).isOne();for(String table:List.of("action_items","learning_events","review_events"))assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE user_id=?",Integer.class,owner)).isZero();
        System.out.println("Action AI real-provider check: one explicitly confirmed call; drafts="+result.items().size()+"; no automatic actions or practice events");
    }
}
