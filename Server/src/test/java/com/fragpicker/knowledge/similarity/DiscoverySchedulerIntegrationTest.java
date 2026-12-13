package com.fragpicker.knowledge.similarity;

import com.fragpicker.ingestion.*;
import com.fragpicker.user.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties={"fragpicker.knowledge.discovery.enabled=true", "fragpicker.knowledge.discovery.poll-delay=100ms"})
@ActiveProfiles("database")
@DirtiesContext
@EnabledIfEnvironmentVariable(named="DB_TEST_URL", matches=".+")
class DiscoverySchedulerIntegrationTest {
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("DB_TEST_URL"));
        registry.add("spring.datasource.username", () -> System.getenv("DB_TEST_USERNAME"));
        registry.add("spring.datasource.password", () -> System.getenv("DB_TEST_PASSWORD"));
    }

    @Autowired UserAccountMapper users;
    @Autowired SubmissionService submissions;
    @Autowired DiscoveryService discovery;
    @Autowired JdbcTemplate jdbc;

    @Test void schedulerCompletesLibraryScanWithoutAnotherClientRequest() throws Exception {
        var account = new UserAccount();
        String name = "auto_" + UUID.randomUUID().toString().substring(0,8);
        account.setUsername(name);
        account.setUsernameNormalized(name);
        account.setPasswordHash("test-only");
        users.insert(account);
        long owner = account.getId();
        try {
            long source = 0;
            for (int i=0; i<4; i++) {
                source = submissions.submit(owner, UUID.randomUUID().toString(),
                        new SubmissionRequest("https://www.bilibili.com/video/BV1GJ411x7h7?share="+i, null)).fragmentId();
            }
            assertThat(discovery.start(owner, source, 0).status()).isEqualTo("PENDING");
            long deadline = System.nanoTime() + 15_000_000_000L;
            while (System.nanoTime() < deadline && jdbc.queryForObject(
                    "SELECT status FROM similarity_discovery WHERE user_id=?", String.class, owner).equals("PENDING")) {
                Thread.sleep(100);
            }
            var result = discovery.get(owner, source, null, 0, 20);
            assertThat(result.status()).isEqualTo("COMPLETE");
            assertThat(result.scanned()).isEqualTo(3);
            assertThat(result.items()).hasSize(3);
        } finally {
            jdbc.update("DELETE FROM users WHERE id=?", owner);
        }
    }
}
