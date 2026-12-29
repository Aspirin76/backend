package tw.edu.survey.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.TransactionException;

import tw.edu.survey.dao.JwtRevocationDao;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "survey.jwt.cleanup.enabled", havingValue = "true", matchIfMissing = true)
class JwtRevocationCleanup {
    private static final Logger LOG = LoggerFactory.getLogger(JwtRevocationCleanup.class);

    private final JwtRevocationDao revocations;

    JwtRevocationCleanup(JwtRevocationDao revocations) {
        this.revocations = revocations;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(cron = "0 0 * * * *", zone = "UTC")
    public void cleanExpired() {
        try {
            revocations.deleteExpired(Instant.now().truncatedTo(ChronoUnit.MILLIS));
        } catch (DataAccessException | TransactionException failure) {
            LOG.warn("Could not clean expired JWT revocations; the next run will retry", failure);
        }
    }
}
