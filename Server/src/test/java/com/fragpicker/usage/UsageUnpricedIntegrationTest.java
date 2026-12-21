package com.fragpicker.usage;

import com.fragpicker.ingestion.*;
import com.fragpicker.user.*;
import java.time.*;
import java.util.*;
import java.math.BigDecimal;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
class UsageUnpricedIntegrationTest {
    @Autowired UsageLedgerService ledger;
    @Autowired UserAccountMapper users;
    @Autowired SubmissionService submissions;
    @Autowired JdbcTemplate jdbc;
    private final List<Long> owners=new ArrayList<>();
    @DynamicPropertySource static void database(DynamicPropertyRegistry r){
        r.add("spring.datasource.url",()->System.getenv("DB_TEST_URL"));r.add("spring.datasource.username",()->System.getenv("DB_TEST_USERNAME"));r.add("spring.datasource.password",()->System.getenv("DB_TEST_PASSWORD"));
        r.add("fragpicker.integrations.chat.enabled",()->false);r.add("fragpicker.usage.pricing-model",()->"");r.add("fragpicker.usage.input-per-million",()->"");r.add("fragpicker.usage.output-per-million",()->"");
    }
    @AfterEach void cleanup(){for(long owner:owners)jdbc.update("DELETE FROM users WHERE id=?",owner);}
    @Test void reportedTokensWithoutPricesRemainUnpricedRatherThanFree(){
        long owner=owner();long video=source(owner);var ticket=ledger.admit(owner,video,UUID.randomUUID().toString(),20);ledger.finish(owner,ticket.id(),100L,20L,5,null);
        var entry=ledger.get(owner,ticket.id());assertThat(entry.state()).isEqualTo("REPORTED");assertThat(entry.estimatedCost()).isNull();assertThat(entry.reservedCost()).isNull();
        var day=ledger.summary(owner,null,null).days().getFirst();assertThat(day.unpricedCalls()).isEqualTo(1);assertThat(day.reportedInputTokens()).isEqualTo(100);
    }
    @Test void unknownPricesRejectMoneyLimitButCountLimitStillWorks(){
        long owner=owner();var b=ledger.budget(owner);
        assertThatThrownBy(()->ledger.update(owner,new UsageLedgerService.Change(0L,true,1,BigDecimal.ONE,b.currentQuote().fingerprint(),false)))
            .isInstanceOfSatisfying(com.fragpicker.common.api.ApiException.class,e->assertThat(e.code()).isEqualTo("MODEL_USAGE_PRICE_REQUIRED"));
        ledger.update(owner,new UsageLedgerService.Change(0L,true,1,null,b.currentQuote().fingerprint(),false));long video=source(owner);
        ledger.admit(owner,video,UUID.randomUUID().toString(),10);
        assertThatThrownBy(()->ledger.admit(owner,video,UUID.randomUUID().toString(),10)).isInstanceOfSatisfying(UsageAdmissionFailure.class,e->assertThat(e.code()).isEqualTo("AI_BUDGET_CALL_LIMIT"));
    }
    @Test void dailyResetDoesNotErasePriorUnknownAdmissionsAndCompletionIsIdempotent(){
        long owner=owner();long video=source(owner);var b=ledger.budget(owner);ledger.update(owner,new UsageLedgerService.Change(0L,true,1,null,b.currentQuote().fingerprint(),false));
        var old=ledger.admit(owner,video,UUID.randomUUID().toString(),10);var yesterday=old.businessDate().minusDays(1);jdbc.update("UPDATE model_usage SET business_date=? WHERE id=?",yesterday,old.id());
        var fresh=ledger.admit(owner,video,UUID.randomUUID().toString(),10);ledger.finish(owner,fresh.id(),10L,2L,3,null);ledger.finish(owner,fresh.id(),null,null,99,"PROVIDER_ERROR");
        assertThat(ledger.get(owner,old.id()).state()).isEqualTo("STARTED");assertThat(ledger.get(owner,fresh.id()).state()).isEqualTo("REPORTED");
        assertThat(ledger.list(owner,yesterday,old.businessDate(),0,1).nextAfter()).isEqualTo(old.id());assertThat(ledger.list(owner,yesterday,old.businessDate(),old.id(),1).items()).hasSize(1);
    }
    private long owner(){var u=new UserAccount();String name="unpriced_"+UUID.randomUUID().toString().replace("-","").substring(0,12);u.setUsername(name);u.setUsernameNormalized(name);u.setPasswordHash("fixture");users.insert(u);owners.add(u.getId());return u.getId();}
    private long source(long owner){return submissions.submit(owner,UUID.randomUUID().toString(),new SubmissionRequest("https://b23.tv/"+UUID.randomUUID(),null)).fragmentId();}
}
